package com.optona.portkiller;

import com.intellij.notification.NotificationGroupManager;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.SearchTextField;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.UIUtil;

import javax.imageio.ImageIO;
import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** Builds the real tool window panel inside a test IDE and drives it against a real listening process. */
public class PortKillerPanelTest extends BasePlatformTestCase {
    private static final int PORT = 47231;
    private Process listener;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        Path source = Files.createTempDirectory("portkiller-test").resolve("Listener.java");
        Files.writeString(source, "public class Listener { public static void main(String[] a) throws Exception {"
                + " java.net.ServerSocket s = new java.net.ServerSocket(" + PORT + "); Thread.sleep(600000); } }");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        listener = new ProcessBuilder(java, source.toString()).inheritIO().start();
        waitFor("the listener to open its port", 30, () -> {
            try (java.net.Socket ignored = new java.net.Socket("127.0.0.1", PORT)) {
                return true;
            } catch (Exception e) {
                return false;
            }
        });
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            if (listener != null) listener.destroyForcibly();
            TestDialogManager.setTestDialog(TestDialog.DEFAULT);
        } finally {
            super.tearDown();
        }
    }

    public void testRegistrations() {
        assertNotNull("menu action", ActionManager.getInstance().getAction("MyDebugPortKiller.KillOnPort"));
        assertNotNull("notification group",
                NotificationGroupManager.getInstance().getNotificationGroup("MyDebug Port Killer"));
    }

    public void testListSearchAndKill() throws Exception {
        PortKillerPanel panel = new PortKillerPanel(getProject());
        JBTable table = UIUtil.findComponentOfType(panel, JBTable.class);
        SearchTextField search = UIUtil.findComponentOfType(panel, SearchTextField.class);
        assertNotNull(table);
        assertNotNull(search);

        // 1. The first scan fills the table without anyone pressing Refresh.
        waitFor("the first scan", 60, () -> table.getRowCount() > 0);
        int total = table.getRowCount();
        assertTrue("more than the test listener is listening on a normal machine", total > 1);
        assertEquals(5, table.getColumnCount());
        assertEquals("Port", table.getColumnName(0));

        // 2. The command line column is filled in (second step on Windows).
        waitFor("the command line of the listener", 60, () -> rowsOfPort(table).stream()
                .anyMatch(r -> String.valueOf(table.getValueAt(r, 4)).contains("Listener.java")));
        int row = rowsOfPort(table).get(0);
        assertEquals(listener.pid(), ((Long) table.getValueAt(row, 1)).longValue());
        assertTrue(String.valueOf(table.getValueAt(row, 2)).toLowerCase().startsWith("java"));

        // 3. Sorting by a column does not break the row mapping.
        table.getRowSorter().toggleSortOrder(1);
        row = rowsOfPort(table).get(0);
        assertEquals(listener.pid(), ((Long) table.getValueAt(row, 1)).longValue());
        table.getRowSorter().toggleSortOrder(0);

        // 4. Search narrows the table by port, by process name and by command line; the status line follows.
        search.setText(Integer.toString(PORT));
        UIUtil.dispatchAllInvocationEvents();
        assertTrue(table.getRowCount() >= 1 && table.getRowCount() < total);
        assertEquals(table.getRowCount(), rowsOfPort(table).size());
        assertTrue(statusText(panel), statusText(panel).startsWith(table.getRowCount() + " of " + total));
        search.setText("listener.JAVA");
        UIUtil.dispatchAllInvocationEvents();
        assertEquals(table.getRowCount(), rowsOfPort(table).size());
        assertTrue(table.getRowCount() >= 1);
        search.setText("no-such-process-xyz");
        UIUtil.dispatchAllInvocationEvents();
        assertEquals(0, table.getRowCount());
        search.setText("");
        UIUtil.dispatchAllInvocationEvents();
        assertEquals(total, table.getRowCount());
        assertTrue(statusText(panel), statusText(panel).startsWith(total + " listening port"));

        // 5. A picture of the panel, to look at.
        search.setText("java");
        UIUtil.dispatchAllInvocationEvents();
        int shown = rowsOfPort(table).get(0);
        table.setRowSelectionInterval(shown, shown);
        paint(panel, new File(System.getProperty("portkiller.shot", "build/ui-check.png")));
        search.setText("");
        UIUtil.dispatchAllInvocationEvents();

        // 6. "No" in the confirmation kills nothing.
        List<PortEntry> victims = new ArrayList<>();
        for (PortEntry e : PortScanner.scan()) if (e.port() == PORT) victims.add(e);
        assertFalse(victims.isEmpty());
        List<String> asked = new ArrayList<>();
        TestDialogManager.setTestDialog(message -> {
            asked.add(message);
            return com.intellij.openapi.ui.Messages.NO;
        });
        KillFlow.confirmAndKill(getProject(), victims, () -> fail("nothing to do after a refused confirmation"));
        assertEquals(1, asked.size());
        assertTrue(asked.get(0), asked.get(0).contains("PID " + listener.pid()) && asked.get(0).contains("port " + PORT));
        Thread.sleep(500);
        assertTrue(listener.isAlive());

        // 7. The IDE itself is refused without asking for a kill.
        List<String> warned = new ArrayList<>();
        TestDialogManager.setTestDialog(message -> {
            warned.add(message);
            return com.intellij.openapi.ui.Messages.OK;
        });
        long self = ProcessHandle.current().pid();
        KillFlow.confirmAndKill(getProject(), List.of(new PortEntry(1, "0.0.0.0", self, "java.exe", "")), () -> fail("refused"));
        assertEquals(1, warned.size());
        assertTrue(warned.get(0), warned.get(0).contains("is this IDE"));

        // 8. "Yes" kills the process, the callback runs and the port is free.
        TestDialogManager.setTestDialog(TestDialog.YES);
        AtomicBoolean done = new AtomicBoolean();
        KillFlow.confirmAndKill(getProject(), victims, () -> done.set(true));
        waitFor("the kill to finish", 60, done::get);
        assertTrue("the process ends", listener.waitFor(10, TimeUnit.SECONDS));
        for (PortEntry e : PortScanner.scan()) assertFalse("port still listed", e.port() == PORT);
    }

    private static List<Integer> rowsOfPort(JBTable table) {
        List<Integer> rows = new ArrayList<>();
        for (int r = 0; r < table.getRowCount(); r++) if (((Integer) table.getValueAt(r, 0)) == PORT) rows.add(r);
        return rows;
    }

    private static String statusText(PortKillerPanel panel) {
        for (JBLabel label : UIUtil.findComponentsOfType(panel, JBLabel.class)) {
            if (label.getText() != null && label.getText().contains("listening port")) return label.getText();
        }
        return "";
    }

    private static void waitFor(String what, int seconds, BooleanSupplier condition) throws InterruptedException {
        long end = System.currentTimeMillis() + seconds * 1000L;
        while (System.currentTimeMillis() < end) {
            UIUtil.dispatchAllInvocationEvents();
            if (condition.getAsBoolean()) return;
            Thread.sleep(100);
        }
        fail("timed out waiting for " + what);
    }

    private static void paint(PortKillerPanel panel, File file) throws Exception {
        panel.setSize(1100, 380);
        layout(panel);
        UIUtil.dispatchAllInvocationEvents();
        layout(panel);
        BufferedImage image = new BufferedImage(1100, 380, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        panel.paint(g);
        g.dispose();
        file.getAbsoluteFile().getParentFile().mkdirs();
        ImageIO.write(image, "png", file);
    }

    private static void layout(Container container) {
        container.doLayout();
        for (Component child : container.getComponents()) if (child instanceof Container c) layout(c);
    }
}
