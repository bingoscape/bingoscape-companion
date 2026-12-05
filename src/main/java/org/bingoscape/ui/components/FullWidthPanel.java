package org.bingoscape.ui.components;

import javax.swing.JPanel;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.LayoutManager;

/**
 * A row for a vertical {@code BoxLayout} that spans the full width and is exactly as tall as its content is
 * now. A fixed maximum size taken when the row was built would keep a row that starts empty (and gets its
 * buttons later) squeezed to its empty height.
 */
public class FullWidthPanel extends JPanel {
    public FullWidthPanel(LayoutManager layout) {
        super(layout);
        setAlignmentX(Component.LEFT_ALIGNMENT);
    }

    @Override
    public Dimension getMaximumSize() {
        return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
    }
}
