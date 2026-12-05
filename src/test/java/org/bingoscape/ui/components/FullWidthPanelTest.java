package org.bingoscape.ui.components;

import org.junit.Test;

import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.border.EmptyBorder;
import java.awt.GridLayout;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** A row that spans the panel's width and is as tall as what it holds now, not when it was created. */
public class FullWidthPanelTest {

    @Test
    public void growsWhenAButtonIsAddedAfterItWasCreatedEmpty() {
        FullWidthPanel row = new FullWidthPanel(new GridLayout(1, 0, 4, 0));
        row.setBorder(new EmptyBorder(4, 0, 0, 0));
        int emptyHeight = row.getMaximumSize().height;

        JButton unlink = new JButton("Unlink");
        row.add(unlink);

        int height = row.getMaximumSize().height;
        assertTrue("taller than when empty", height > emptyHeight);
        assertEquals(row.getPreferredSize().height, height);
        assertEquals(Integer.MAX_VALUE, row.getMaximumSize().width);
    }

    @Test
    public void inAVerticalBoxTheButtonGetsItsFullHeight() {
        JPanel column = new JPanel();
        column.setLayout(new BoxLayout(column, BoxLayout.Y_AXIS));
        FullWidthPanel row = new FullWidthPanel(new GridLayout(1, 0, 4, 0));
        column.add(row);
        column.setSize(240, 400);
        column.doLayout();

        JButton unlink = new JButton("Unlink");
        row.add(unlink);
        // what the panel's revalidate() does
        column.invalidate();
        column.doLayout();
        row.doLayout();

        assertEquals(unlink.getPreferredSize().height, unlink.getHeight());
    }
}
