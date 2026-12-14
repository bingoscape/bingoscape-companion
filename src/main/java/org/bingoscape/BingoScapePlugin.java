package org.bingoscape;

import com.google.inject.Provides;

import javax.inject.Inject;

import lombok.extern.slf4j.Slf4j;
import lombok.Getter;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.SoundEffectID;
import net.runelite.api.events.GameStateChanged;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.ClientUI;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.util.ImageUtil;
import net.runelite.client.task.Schedule;
import net.runelite.client.ui.DrawManager;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.input.KeyManager;
import net.runelite.client.input.MouseManager;
import net.runelite.client.util.HotkeyListener;
import org.bingoscape.board.BingoBoardOverlay;
import org.bingoscape.board.BoardDiff;
import org.bingoscape.board.BoardInputListener;
import org.bingoscape.board.BoardState;
import org.bingoscape.board.ScreenshotPreviewDialog;
import org.bingoscape.notifications.BoardNotifications;
import org.bingoscape.notifications.Notification;
import org.bingoscape.services.EventActivity;
import org.bingoscape.services.ApiKeys;
import org.bingoscape.services.BingoScapeApiService;
import org.bingoscape.ui.ConnectionStatus;
import org.bingoscape.models.DeviceCode;
import org.bingoscape.models.DeviceCodeRequest;
import org.bingoscape.services.DeviceLinkFlow;
import net.runelite.client.util.LinkBrowser;
import org.bingoscape.services.TileImageCache;

import java.time.temporal.ChronoUnit;
import java.awt.image.BufferedImage;
import java.awt.Image;
import java.awt.Graphics;
import java.io.IOException;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import javax.swing.*;

import okhttp3.*;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.bingoscape.models.*;

import org.bingoscape.models.AutoSubmissionMetadata;
import org.bingoscape.services.AutoSubmissionHandler;
import org.bingoscape.services.TileRequirementMatcher;
import net.runelite.client.events.NpcLootReceived;
import net.runelite.client.plugins.loottracker.LootReceived;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Consumer;
import java.util.Date;

@Slf4j
@PluginDescriptor(
        name = "BingoScape",
        description = "Participate in bingo events with your clan or friends",
        tags = {"bingo", "clan", "event", "minigame"}
)
public class BingoScapePlugin extends Plugin {
    // Constants
    private static final String ICON_PATH = "/sidepanel_icon.png";
    private static final String PNG_FORMAT = "png";
    private static final MediaType MEDIA_TYPE_PNG = MediaType.parse("image/png");

    // Injected components
    @Inject
    private Client client;

    @Inject
    private ClientUI clientUI;

    @Inject
    private ClientThread clientThread;

    @Getter
    @Inject
    private BingoScapeConfig config;

    @Inject
    private ClientToolbar clientToolbar;

    @Inject
    private OkHttpClient httpClient;

    @Inject
    private DrawManager drawManager;

    @Inject
    private OverlayManager overlayManager;

    @Inject
    private BingoCodephraseOverlay codephraseOverlay;

    @Inject
    private ScheduledExecutorService executor;

    @Inject
    private Gson gson;

    @Inject
    private BingoScapeApiService apiService;

    @Inject
    private TileRequirementMatcher requirementMatcher;

    @Inject
    private AutoSubmissionHandler autoSubmissionHandler;

    @Inject
    private org.bingoscape.services.TeamDropPoller teamDropPoller;

    @Inject
    private org.bingoscape.notifications.DropNotificationOverlay dropOverlay;

    @Getter
    @Inject
    private net.runelite.client.game.ItemManager itemManager;

    @Inject
    private MouseManager mouseManager;

    @Inject
    private KeyManager keyManager;

    @Inject
    private BingoBoardOverlay boardOverlay;

    @Inject
    private BoardInputListener boardInputListener;

    @Inject
    private BoardState boardState;

    @Inject
    @Getter
    private TileImageCache tileImageCache;

    // Plugin components
    private NavigationButton navButton;
    private DeviceLinkFlow deviceLinkFlow;
    // The code of the link in progress, for "Open browser"
    private volatile DeviceCode pendingLinkCode;
    private BingoScapePanel panel;
    private JDialog screenshotPreviewDialog;

    private final HotkeyListener boardHotkeyListener = new HotkeyListener(() -> config.boardToggleHotkey()) {
        @Override
        public void hotkeyPressed() {
            toggleBoard();
        }
    };

    // State (written from HTTP callback threads, read by overlays on the client thread)
    private final List<EventData> activeEvents = new CopyOnWriteArrayList<>();
    @Getter
    private volatile EventData currentEvent;
    @Getter
    private volatile Bingo currentBingo;
    private boolean isLoggedIn;
    // Who the API key belongs to, or why there is no connection; shown in the panel
    private volatile ConnectionStatus connectionStatus = ConnectionStatus.checking();
    // The "legacy API key" chat warning is shown once per session
    private volatile boolean legacyKeyWarningShown;
    // Bumped on every connect(), so answers of an older key are ignored
    private final java.util.concurrent.atomic.AtomicInteger connectGeneration = new java.util.concurrent.atomic.AtomicInteger();
    // Event, bingo and team the team drop feed is baselined for
    private volatile String teamDropScope = "";
    // Event and team the shown bingo was last loaded for; a board of another team is never diffed against it
    private volatile String boardScope = "";
    private final Object boardSwapLock = new Object();

    @Override
    protected void startUp() {
        // Load the icon for the side panel
        final BufferedImage icon = ImageUtil.loadImageResource(getClass(), ICON_PATH);

        deviceLinkFlow = new DeviceLinkFlow(apiService, DeviceLinkFlow.Scheduler.of(executor));

        // Create and initialize the side panel
        panel = new BingoScapePanel(this, executor);
        navButton = NavigationButton.builder()
                .tooltip("BingoScape")
                .icon(icon)
                .priority(5)
                .panel(panel)
                .build();

        clientToolbar.addNavigation(navButton);
        overlayManager.add(codephraseOverlay);
        overlayManager.add(boardOverlay);
        overlayManager.add(dropOverlay);
        mouseManager.registerMouseListener(boardInputListener);
        mouseManager.registerMouseWheelListener(boardInputListener);
        keyManager.registerKeyListener(boardInputListener);
        keyManager.registerKeyListener(boardHotkeyListener);

        teamDropPoller.configureBoardRefresh(
                () -> currentBingo == null || currentBingo.getId() == null ? null : currentBingo.getId().toString(),
                this::refreshBingoBoard);
        teamDropPoller.configureBattleshipBingo(() -> {
            Bingo bingo = currentBingo;
            return bingo != null && bingo.getId() != null && bingo.getBingoType() == BingoType.BATTLESHIP
                    ? bingo.getId().toString() : null;
        });
        // No running event: no stream, and the feed is polled once a minute
        teamDropPoller.configureActivity(() -> EventActivity.hasActiveEvent(activeEvents, new Date()));
        updateTeamDropPolling(false);

        connect();
    }

    /**
     * Checks the link or API key with BingoScape, shows who it belongs to (or why it does not work) and loads
     * the events. Runs on startup, when the key or server settings change, after linking and from the panel's
     * reload button.
     */
    public void connect() {
        int generation = connectGeneration.incrementAndGet();
        if (deviceLinkFlow != null && deviceLinkFlow.isRunning() && !apiService.hasCredential()) {
            // Keep showing the link code; linking connects when it is done
            return;
        }
        if (!hasApiKey()) {
            setConnectionStatus(ConnectionStatus.notConfigured());
            clearEvents();
            return;
        }

        setConnectionStatus(ConnectionStatus.checking());
        // The server's minimum plugin version first: an outdated plugin stops here. A server without
        // /v1/meta (or no answer) does not block; the key check then reports what is wrong.
        apiService.fetchMeta(
            meta -> {
                if (generation != connectGeneration.get()) {
                    return;
                }
                if (meta != null && meta.requiresUpdate(PluginVersion.VERSION)) {
                    log.warn("BingoScape requires plugin {} or newer; this is {}", meta.getMinPluginVersion(), PluginVersion.VERSION);
                    ConnectionStatus status = ConnectionStatus.updateRequired(meta.getMinPluginVersion());
                    setConnectionStatus(status);
                    clearEvents();
                    teamDropPoller.stop();
                    showErrorMessage(status.detail());
                    return;
                }
                verifyConnection(generation);
            },
            error -> {
                if (generation == connectGeneration.get()) {
                    verifyConnection(generation);
                }
            });
    }

    private void verifyConnection(int generation) {
        apiService.verifyKey(
            auth -> {
                if (generation != connectGeneration.get()) {
                    return;
                }
                ConnectionStatus connected = ConnectionStatus.connected(auth.getUser(), apiService.isLinked());
                setConnectionStatus(connected);
                String legacy = connected.legacyKeyWarning();
                if (legacy != null && !legacyKeyWarningShown) {
                    // Once per session: legacy keys still work, but linking replaces them
                    legacyKeyWarningShown = true;
                    showErrorMessage(legacy);
                }
                loadEvents(generation);
            },
            error -> {
                if (generation != connectGeneration.get()) {
                    return;
                }
                log.warn("BingoScape connection failed ({}): {}", error.getCode(), error.getMessage());
                ConnectionStatus status = ConnectionStatus.fromError(error);
                setConnectionStatus(status);
                // A network problem keeps the events already shown; a bad key or server cannot load any
                if (status.getState() != ConnectionStatus.State.UNREACHABLE) {
                    clearEvents();
                }
                showErrorMessage(error.getMessage());
            }
        );
    }

    // ---------------------------------------------------------------- account link

    /**
     * Starts linking this RuneLite to a bingoscape.org account: shows a code in the panel and opens the page
     * where the player approves it. The logged-in account's name and hash are shown on that page.
     */
    public void startLink() {
        clientThread.invokeLater(() -> {
            String rsn = isLoggedIn ? getAccountName() : null;
            String accountHash = isLoggedIn ? getAccountHash() : null;
            String deviceName = "RuneLite on " + System.getProperty("os.name", "this computer");
            deviceLinkFlow.start(new DeviceCodeRequest(deviceName, rsn, accountHash), new DeviceLinkFlow.Listener() {
                @Override
                public void onCode(DeviceCode code) {
                    pendingLinkCode = code;
                    setConnectionStatus(ConnectionStatus.linking(code));
                    openLinkPage();
                }

                @Override
                public void onLinked(org.bingoscape.models.User user) {
                    pendingLinkCode = null;
                    String name = user == null ? null : user.getName();
                    showSuccessMessage(name == null ? "RuneLite is linked." : "RuneLite is linked to " + name + ".");
                    updateTeamDropPolling(true);
                    connect();
                }

                @Override
                public void onEnded(DeviceLinkFlow.Outcome outcome, String message) {
                    pendingLinkCode = null;
                    showErrorMessage(message);
                    connect();
                }
            });
        });
    }

    /** Opens the approval page of the link in progress. */
    public void openLinkPage() {
        DeviceCode code = pendingLinkCode;
        if (code == null) {
            return;
        }
        String url = code.getVerificationUriComplete() != null ? code.getVerificationUriComplete() : code.getVerificationUri();
        if (url != null && (url.startsWith("https://") || url.startsWith("http://localhost"))) {
            LinkBrowser.browse(url);
        }
    }

    public void cancelLink() {
        deviceLinkFlow.cancel();
        pendingLinkCode = null;
        connect();
    }

    /**
     * Ends the link on the server and forgets it on this computer. When the server cannot be told (offline,
     * an older server), the device stays listed on the website until unlinked there.
     */
    public void unlink() {
        apiService.revokeLink(error -> {
            if (error == null) {
                showSuccessMessage("Unlinked. This RuneLite was removed from your bingoscape.org account.");
            } else {
                log.warn("Ending the link on the server failed ({}): {}", error.getCode(), error.getMessage());
                showSuccessMessage("Unlinked on this computer. To remove it from your account too, unlink it on "
                        + "bingoscape.org (Profile > RuneLite).");
            }
        });
        updateTeamDropPolling(true);
        connect();
    }

    private void loadEvents(int generation) {
        String pinnedBingoId = config.pinnedBingoId();
        apiService.fetchEvents(
            events -> {
                if (generation != connectGeneration.get()) {
                    return;
                }
                activeEvents.clear();
                activeEvents.addAll(events);
                sortEvents(activeEvents);
                panel.updateEventsList(activeEvents);
                selectPinnedBingo(pinnedBingoId, events);
            },
            error -> {
                log.warn("Failed to load events ({}): {}", error.getCode(), error.getMessage());
                if (error.isKeyRejected()) {
                    setConnectionStatus(ConnectionStatus.fromError(error));
                }
                showErrorMessage(error.getMessage());
            }
        );
    }

    /** Loads the pinned bingo, if any. A pin that is not a valid id is dropped. */
    private void selectPinnedBingo(String pinnedBingoId, List<EventData> events) {
        if (pinnedBingoId == null || pinnedBingoId.isEmpty()) {
            return;
        }
        UUID pinnedId;
        try {
            pinnedId = UUID.fromString(pinnedBingoId);
        } catch (IllegalArgumentException e) {
            log.warn("Ignoring invalid pinned bingo id {}", pinnedBingoId);
            unpinBingo();
            return;
        }
        for (EventData event : events) {
            if (event.getBingos() != null && event.getBingos().stream().anyMatch(b -> pinnedId.equals(b.getId()))) {
                setEventDetails(event);
                apiService.refreshBingoBoard(
                    pinnedId,
                    this::selectBingo,
                    error -> log.warn("Failed to load pinned bingo: {}", error.getMessage())
                );
                break;
            }
        }
    }

    private void clearEvents() {
        activeEvents.clear();
        currentEvent = null;
        panel.updateEventsList(activeEvents);
        panel.updateEventDetails(null);
    }

    private void setConnectionStatus(ConnectionStatus status) {
        connectionStatus = status;
        refreshConnectionPanel();
    }

    /** Re-renders the status line: team of the selected event and the account warning may have changed. */
    private void refreshConnectionPanel() {
        EventData event = currentEvent;
        String teamName = event == null || event.getUserTeam() == null ? null : event.getUserTeam().getName();
        ConnectionStatus status = connectionStatus;
        clientThread.invokeLater(() -> {
            String warning = status.accountWarning(isLoggedIn ? getAccountName() : null);
            if (warning == null) {
                warning = status.legacyKeyWarning();
            }
            panel.updateConnection(status, teamName, warning);
        });
    }

    @Override
    protected void shutDown() {
        deviceLinkFlow.cancel();
        teamDropPoller.stop();
        dropOverlay.clear();
        overlayManager.remove(dropOverlay);
        clientToolbar.removeNavigation(navButton);
        overlayManager.remove(codephraseOverlay);
        overlayManager.remove(boardOverlay);
        mouseManager.unregisterMouseListener(boardInputListener);
        mouseManager.unregisterMouseWheelListener(boardInputListener);
        keyManager.unregisterKeyListener(boardInputListener);
        keyManager.unregisterKeyListener(boardHotkeyListener);
        boardState.hide();
        boardState.resetCaptures();
        tileImageCache.clear();

        BingoScapePanel closingPanel = panel;
        JDialog closingDialog = screenshotPreviewDialog;
        screenshotPreviewDialog = null;
        SwingUtilities.invokeLater(() -> {
            closingPanel.shutdown();
            if (closingDialog != null) {
                closingDialog.dispose();
            }
        });
    }

    @Subscribe
    public void onConfigChanged(ConfigChanged event) {
        if (!BingoScapeConfig.CONFIG_GROUP.equals(event.getGroup())) {
            return;
        }

        switch (event.getKey()) {
            case "apiKey": {
                String key = config.apiKey();
                String trimmed = ApiKeys.normalize(key);
                if (!trimmed.equals(key)) {
                    // Saving the trimmed key fires another change, which connects
                    config.apiKey(trimmed);
                    return;
                }
                if (!ApiKeys.looksLikeKey(trimmed)) {
                    showErrorMessage("That does not look like a BingoScape API key (they start with "
                            + ApiKeys.PREFIX + "). Copy it again from bingoscape.org (Profile > RuneLite).");
                }
                if (!trimmed.isEmpty() && apiService.isLinked()) {
                    // A key pasted by hand replaces the link (Advanced)
                    apiService.unlink();
                    showSuccessMessage("Using the pasted API key instead of the linked account.");
                }
                updateTeamDropPolling(true);
                connect();
                return;
            }
            case "apiBaseUrl":
            case "allowCustomServer":
                updateTeamDropPolling(true);
                connect();
                return;
            case "showToastNotifications":
            case "showTeamDropNotifications":
            case "showTileCompletedNotifications":
                updateTeamDropPolling(false);
                return;
            default:
                break;
        }
        if (!"boardDisplayMode".equals(event.getKey())) {
            return;
        }

        // Close whichever board view no longer matches the selected mode
        if (config.boardDisplayMode() == BoardDisplayMode.WINDOW) {
            hideBoard();
        } else {
            SwingUtilities.invokeLater(panel::disposeBoardWindow);
        }
    }

    @Subscribe
    public void onGameStateChanged(GameStateChanged gameStateChanged) {
        switch (gameStateChanged.getGameState()) {
            case HOPPING:
            case LOGGING_IN:
            case LOGIN_SCREEN:
            case LOGIN_SCREEN_AUTHENTICATOR:
            case CONNECTION_LOST:
                dropOverlay.clear();
                break;
            default:
                break;
        }

        switch (gameStateChanged.getGameState()) {
            case LOGGED_IN:
                updateTeamDropPolling(false);
                break;
            case LOGIN_SCREEN:
            case CONNECTION_LOST:
                teamDropPoller.stop();
                break;
            default:
                break;
        }

        // Only update login state if transitioning to LOGGED_IN from a non-logged-in state
        if (gameStateChanged.getGameState() == GameState.LOGGED_IN && !isLoggedIn) {
            isLoggedIn = true;
            if (hasApiKey()) {
                fetchActiveEvents();
            }
            refreshConnectionPanel();
        } else if (gameStateChanged.getGameState() == GameState.LOGIN_SCREEN) {
            isLoggedIn = false;
            refreshConnectionPanel();
        }
    }

    public void fetchActiveEvents() {
        if (!hasApiKey()) {
            return;
        }

        apiService.fetchActiveEvents(
            events -> {
                activeEvents.clear();
                activeEvents.addAll(events);
                sortEvents(activeEvents);
                panel.updateEventsList(activeEvents);
            },
            error -> {
                if (error.isKeyRejected()) {
                    setConnectionStatus(ConnectionStatus.fromError(error));
                }
                showErrorMessage(error.getMessage());
            }
        );
    }

    private void sortEvents(List<EventData> events) {
        Date now = new Date();
        
        // Filter events based on configuration
        events.removeIf(event -> {
            // Filter past events
            if (config.hidePastEvents() && event.getEndDate().before(now)) {
                return true;
            }
            
            // Filter locked events
            if (config.hideLockedEvents() && event.isLocked()) {
                return true;
            }
            
            // Filter upcoming events
            if (config.hideUpcomingEvents() && event.getStartDate().after(now)) {
                return true;
            }
            
            return false;
        });

        // Sort remaining events
        events.sort((e1, e2) -> {
            // First sort by locked status (active events first)
            if (e1.isLocked() != e2.isLocked()) {
                return e1.isLocked() ? 1 : -1;
            }

            // Then sort by start date (upcoming events first)
            boolean e1Upcoming = e1.getStartDate().after(now);
            boolean e2Upcoming = e2.getStartDate().after(now);
            
            if (e1Upcoming != e2Upcoming) {
                return e1Upcoming ? -1 : 1;
            }

            // For events with the same status, sort by start date (most recent first)
            int dateComparison = e2.getStartDate().compareTo(e1.getStartDate());
            if (dateComparison != 0) {
                return dateComparison;
            }

            // Finally, sort alphabetically by title
            return e1.getTitle().compareToIgnoreCase(e2.getTitle());
        });
    }

    public void setEventDetails(EventData eventData) {
        currentEvent = eventData;
        panel.updateEventDetails(eventData);
        refreshConnectionPanel();

        Bingo bingo = pickBingo(eventData);
        if (bingo != null) {
            selectBingo(bingo);
        }
        rebaselineTeamDropsIfScopeChanged();
    }

    /**
     * Starts or stops the team drop feed for the current game state and config.
     *
     * @param apiKeyChanged forget an earlier 401/403 and start from a fresh baseline
     */
    private void updateTeamDropPolling(boolean apiKeyChanged) {
        if (client.getGameState() != GameState.LOGGED_IN) {
            teamDropPoller.stop();
        } else if (apiKeyChanged) {
            teamDropPoller.restart();
        } else if (teamDropPoller.isEnabled()) {
            teamDropPoller.start(this::getAccountName);
        } else {
            teamDropPoller.stop();
        }
    }

    /**
     * Event and team a board belongs to; the same board of another team must not be diffed.
     */
    private static String teamScope(EventData event) {
        return event == null ? "" : event.getId() + "/" + (event.getUserTeam() == null ? "" : event.getUserTeam().getName());
    }

    private void rebaselineTeamDropsIfScopeChanged() {
        EventData event = currentEvent;
        Bingo bingo = currentBingo;
        String scope = teamScope(event) + "|" + (bingo == null ? "" : bingo.getId());
        if (!scope.equals(teamDropScope)) {
            teamDropScope = scope;
            teamDropPoller.rebaseline();
        }
    }

    /**
     * The bingo to show for an event: the pinned one, else the current one if it belongs to the event,
     * else the first. The panel uses the same rule, so both agree regardless of which thread runs first.
     */
    public Bingo pickBingo(EventData eventData) {
        List<Bingo> bingos = eventData.getBingos() == null ? List.of() : new ArrayList<>(eventData.getBingos());
        if (bingos.isEmpty()) {
            return null;
        }

        String pinnedId = config.pinnedBingoId();
        Bingo current = currentBingo;
        for (Bingo bingo : bingos) {
            if (bingo.getId().toString().equals(pinnedId)) {
                return bingo;
            }
        }
        if (current != null) {
            for (Bingo bingo : bingos) {
                if (bingo.getId().equals(current.getId())) {
                    return bingo;
                }
            }
        }
        return bingos.get(0);
    }

    public void selectBingo(Bingo bingo) {
        synchronized (boardSwapLock) {
            boardScope = teamScope(currentEvent);
            currentBingo = bingo;
        }
        panel.displayBingoBoard(currentBingo);
        rebaselineTeamDropsIfScopeChanged();

        // Rebuild requirement matcher lookup maps for auto-submission
        // The matcher will query currentBingo directly from the plugin
        requirementMatcher.rebuildLookupMaps();

        if (bingo != null) {
            log.info("Selected bingo '{}' - Auto-submission ready. {}", bingo.getTitle(), requirementMatcher.getStats());
        } else {
            log.info("Cleared bingo selection - Auto-submission disabled");
        }
    }

    public void takeScreenshot(UUID tileId, Consumer<byte[]> callback) {
        // Unlike the old window, the board overlay is drawn into the game frame; keep it out of the capture.
        // The frame listener is registered from the client thread so it fires for a frame drawn after
        // the suppression flag is set.
        // A counter rather than a flag, so overlapping captures (auto + manual) all exclude the board.
        boardState.beginCapture();
        clientThread.invokeLater(() -> drawManager.requestNextFrameListener(image -> {
            boardState.endCapture();
            executor.submit(() -> {
                try {
                    BufferedImage screenshot = convertToBufferedImage(image);
                    byte[] screenshotBytes = convertImageToBytes(screenshot);
                    callback.accept(screenshotBytes);
                } catch (IOException e) {
                    log.error("Failed to process screenshot", e);
                    showErrorMessage("Failed to take screenshot for submission.");
                    callback.accept(null);
                }
            });
        }));
    }

    /**
     * Manual submission from the board overlay: capture, let the user confirm in a preview dialog, then submit.
     */
    public void captureAndPreviewSubmission(Tile tile) {
        takeScreenshot(tile.getId(), screenshotBytes -> SwingUtilities.invokeLater(() -> {
            // takeScreenshot already reported the failure in chat
            if (screenshotBytes == null) {
                return;
            }

            if (screenshotPreviewDialog != null) {
                screenshotPreviewDialog.dispose();
            }
            screenshotPreviewDialog = ScreenshotPreviewDialog.create(
                    SwingUtilities.getWindowAncestor(client.getCanvas()),
                    tile,
                    screenshotBytes,
                    bytes -> submitTileCompletionWithScreenshot(tile.getId(), bytes));
            screenshotPreviewDialog.setVisible(true);
        }));
    }

    private BufferedImage convertToBufferedImage(Image image) {
        BufferedImage screenshot = new BufferedImage(
                image.getWidth(null),
                image.getHeight(null),
                BufferedImage.TYPE_INT_ARGB
        );
        Graphics graphics = screenshot.getGraphics();
        graphics.drawImage(image, 0, 0, null);
        graphics.dispose();
        return screenshot;
    }

    private byte[] convertImageToBytes(BufferedImage image) throws IOException {
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        ImageIO.write(image, PNG_FORMAT, outputStream);
        return outputStream.toByteArray();
    }

    public void submitTileCompletionWithScreenshot(UUID tileId, byte[] screenshotBytes) {
        apiService.submitTileCompletion(
            tileId,
            screenshotBytes,
            updatedBingo -> {
                showSuccessMessage("Tile submission sent to BingoScape!");
                updateCurrentBingoAndPanel(updatedBingo);
            },
            error -> {
                showErrorMessage(error.getMessage());
                if (error.isLocked()) {
                    // Our copy of the bingo is stale; reload so the board shows it as locked
                    refreshBingoBoard();
                }
            }
        );
    }

    /**
     * Submits a tile completion automatically with metadata and tells the player how it went: approved,
     * waiting for review (and why), or failed.
     */
    public void submitTileAutomaticWithMetadata(UUID tileId, byte[] screenshotBytes, AutoSubmissionMetadata metadata,
                                                String itemName) {
        apiService.submitTileAutomatic(
            tileId,
            screenshotBytes,
            metadata,
            result -> {
                log.info("Auto-submission for tile {}: approved={}, reason={}, duplicate={}", tileId,
                        result.isAutoApproved(), result.getAutoMatchReason(), result.isDuplicate());
                updateCurrentBingoAndPanel(result.getBingo());
                if (config.showAutoSubmitNotifications() && !result.isDuplicate()) {
                    showSuccessMessage(AutoSubmissionMessages.forResult(itemName, result));
                }
            },
            error -> {
                log.warn("Auto-submission failed (HTTP {}, {}): {}", error.getStatusCode(), error.getCode(), error.getMessage());
                // Failures are always shown: the player would otherwise think the drop was submitted
                showErrorMessage(AutoSubmissionMessages.forFailure(itemName, error));
                if (error.isKeyRejected()) {
                    setConnectionStatus(ConnectionStatus.fromError(error));
                }
                if (error.isLocked()) {
                    // Reloading marks the bingo locked locally, which stops further auto-submission attempts
                    refreshBingoBoard();
                }
            }
        );
    }

    public void refreshBingoBoard() {
        refreshBingoBoard(null);
    }

    /**
     * Reloads the current bingo; {@code onDone} runs after success or failure (on an HTTP callback thread).
     */
    public void refreshBingoBoard(Runnable onDone) {
        if (currentBingo == null || !hasApiKey()) {
            if (onDone != null) {
                onDone.run();
            }
            return;
        }

        String requestScope = teamScope(currentEvent);
        apiService.refreshBingoBoard(
            currentBingo.getId(),
            currentBingo,
            requestScope,
            bingo -> {
                updateCurrentBingoAndPanel(bingo, requestScope);
                if (onDone != null) {
                    onDone.run();
                }
            },
            // 304: the board is unchanged, so keep it and announce nothing
            () -> {
                if (onDone != null) {
                    onDone.run();
                }
            },
            error -> {
                log.error("Failed to refresh bingo board (HTTP {}): {}", error.getStatusCode(), error.getMessage());
                if (onDone != null) {
                    onDone.run();
                }
            }
        );
    }

    public boolean isBoardVisible() {
        return boardState.isVisible();
    }

    public void toggleBoard() {
        if (config.boardDisplayMode() == BoardDisplayMode.OVERLAY && boardState.isVisible()) {
            hideBoard();
        } else {
            showBoard();
        }
    }

    public void showBoard() {
        Bingo bingo = currentBingo;
        if (bingo == null) {
            showErrorMessage("Select a bingo board first.");
            return;
        }

        if (config.boardDisplayMode() == BoardDisplayMode.WINDOW) {
            panel.openBoardWindow(bingo);
            return;
        }

        boardState.show();
        panel.setBoardButtonState(true);
    }

    public void hideBoard() {
        boardState.hide();
        panel.setBoardButtonState(false);
    }

    public void reloadBoard() {
        boardState.startReload();
        refreshBingoBoard(boardState::finishReload);
    }

    public void toggleBoardPin() {
        Bingo bingo = currentBingo;
        if (bingo == null) {
            return;
        }

        if (bingo.getId().toString().equals(config.pinnedBingoId())) {
            unpinBingo();
        } else {
            pinBingo(bingo.getId());
        }
        panel.refreshPinState();
    }

    private void updateCurrentBingoAndPanel(Bingo updatedBingo) {
        updateCurrentBingoAndPanel(updatedBingo, teamScope(currentEvent));
    }

    /**
     * Swaps in a freshly loaded bingo and announces what changed compared to the previous copy. Nothing is
     * announced for the first load, another bingo, or when the team changed since the previous copy or the
     * request ({@code requestScope}).
     */
    private void updateCurrentBingoAndPanel(Bingo updatedBingo, String requestScope) {
        List<BoardDiff.Event> changes;
        synchronized (boardSwapLock) {
            String scope = teamScope(currentEvent);
            // A response of a request made under another team than the current one is not comparable either
            changes = BoardDiff.compute(currentBingo, boardScope, updatedBingo, scope.equals(requestScope) ? scope : null);
            boardScope = scope;
            currentBingo = updatedBingo;
        }
        for(EventData e : activeEvents) {
            // Swap in a new list instead of mutating: the panel iterates these lists on the EDT
            List<Bingo> bingos = new ArrayList<>(e.getBingos());
            bingos.replaceAll(b -> b.getId().equals(updatedBingo.getId()) ? updatedBingo : b);
            e.setBingos(bingos);
        }
        panel.displayBingoBoard(updatedBingo);

        // Rebuild requirement matcher lookup maps after bingo changes
        // The matcher will query currentBingo directly from the plugin
        requirementMatcher.rebuildLookupMaps();

        showBoardChanges(changes, updatedBingo.getTitle());
    }

    /**
     * Queues the popups for tier unlocks and battleship shots. The diff ignores the marker setting, so a
     * hidden mark is still announced; each popup type has its own switch.
     */
    private void showBoardChanges(List<BoardDiff.Event> changes, String bingoTitle) {
        if (changes.isEmpty()) {
            return;
        }
        clientThread.invoke(() -> {
            if (!config.showToastNotifications()) {
                return;
            }
            boolean shot = false;
            for (BoardDiff.Event change : changes) {
                boolean tier = change instanceof BoardDiff.TierUnlocked;
                if (tier ? !config.showTierUnlockNotifications() : !config.showBattleshipNotifications()) {
                    continue;
                }
                Notification popup = BoardNotifications.toNotification(change, bingoTitle);
                if (popup != null) {
                    dropOverlay.enqueue(popup);
                    shot |= !tier;
                }
            }
            if (shot && config.battleshipSound()) {
                client.playSoundEffect(SoundEffectID.UI_BOOP);
            }
        });
    }

    private void showErrorMessage(String message) {
        clientThread.invokeLater(() ->
                client.addChatMessage(ChatMessageType.GAMEMESSAGE, "", "BingoScape: " + message, null));
    }

    private void showSuccessMessage(String message) {
        clientThread.invokeLater(() ->
                client.addChatMessage(ChatMessageType.GAMEMESSAGE, "", "BingoScape: " + message, null));
    }

    /** True when the plugin is linked or has an API key. */
    private boolean hasApiKey() {
        return apiService.hasCredential();
    }

    public void pinBingo(UUID bingoId) {
        config.pinnedBingoId(bingoId.toString());
    }

    public void unpinBingo() {
        config.pinnedBingoId("");
    }

    public BingoScapePanel getPanel() {
        return panel;
    }

    /**
     * The RuneLite account hash of the logged-in account as text, or null when not logged in. Client thread.
     */
    public String getAccountHash() {
        long hash = client.getAccountHash();
        return hash == -1 ? null : String.valueOf(hash);
    }

    /** The current game tick, used to identify a drop. Client thread. */
    public int getTickCount() {
        return client.getTickCount();
    }

    /**
     * Gets the current logged-in RuneScape account name.
     */
    public String getAccountName() {
        if (client != null && client.getLocalPlayer() != null) {
            return client.getLocalPlayer().getName();
        }
        return null;
    }

    @Subscribe
    public void onNpcLootReceived(NpcLootReceived event) {
        autoSubmissionHandler.onNpcLootReceived(event);
    }

    @Subscribe
    public void onLootReceived(LootReceived event) {
        autoSubmissionHandler.onLootReceived(event);
    }

    @Schedule(period = 60, unit = ChronoUnit.SECONDS)
    public void cleanupAutoSubmissionCooldowns() {
        autoSubmissionHandler.cleanupCooldowns();
    }

    @Provides
    BingoScapeConfig provideConfig(ConfigManager configManager) {
        return configManager.getConfig(BingoScapeConfig.class);
    }
}
