package com.optona.portkiller;

import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Confirmation, the kill itself (in the background) and the result message; shared by the tool window and the menu action. */
final class KillFlow {

    private KillFlow() {}

    /** Must be called on the UI thread. {@code afterwards} runs on the UI thread once the kills have finished. */
    static void confirmAndKill(Project project, List<PortEntry> selection, Runnable afterwards) {
        // Several ports can belong to one process: one line and one kill per PID.
        Map<Long, List<PortEntry>> byPid = new LinkedHashMap<>();
        for (PortEntry e : selection) byPid.computeIfAbsent(e.pid(), k -> new ArrayList<>()).add(e);

        List<String> refused = new ArrayList<>();
        byPid.keySet().removeIf(pid -> {
            String refusal = ProcessKiller.refusal(pid);
            if (refusal != null) refused.add(refusal);
            return refusal != null;
        });
        if (byPid.isEmpty()) {
            if (!refused.isEmpty()) {
                Messages.showWarningDialog(project, String.join("\n", refused) + "\nIt is not killed.", "MyDebug Port Killer");
            }
            return;
        }

        StringBuilder text = new StringBuilder(byPid.size() == 1 ? "Kill this process?\n\n" : "Kill these " + byPid.size() + " processes?\n\n");
        for (Map.Entry<Long, List<PortEntry>> e : byPid.entrySet()) text.append(line(e.getKey(), e.getValue())).append('\n');
        if (!refused.isEmpty()) text.append("\nSkipped: ").append(String.join(" ", refused)).append('\n');
        text.append("\nUnsaved work in the process is lost.");
        if (Messages.showYesNoDialog(project, text.toString(), "MyDebug Port Killer", "Kill", "Cancel",
                Messages.getWarningIcon()) != Messages.YES) {
            return;
        }

        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            List<String> killed = new ArrayList<>();
            List<String> failed = new ArrayList<>();
            for (Map.Entry<Long, List<PortEntry>> e : byPid.entrySet()) {
                String error = ProcessKiller.kill(e.getKey());
                if (error == null) killed.add(line(e.getKey(), e.getValue()));
                else failed.add(line(e.getKey(), e.getValue()) + "\n    " + error);
            }
            ApplicationManager.getApplication().invokeLater(() -> {
                if (project.isDisposed()) return;
                if (!killed.isEmpty()) {
                    NotificationGroupManager.getInstance().getNotificationGroup("MyDebug Port Killer")
                            .createNotification("Killed " + String.join("; ", killed), NotificationType.INFORMATION)
                            .notify(project);
                }
                if (!failed.isEmpty()) {
                    Messages.showErrorDialog(project, "Could not kill:\n\n" + String.join("\n", failed)
                            + "\n\nA process of another user or a system service needs an IDE that runs as administrator.",
                            "MyDebug Port Killer");
                }
                afterwards.run();
            }, ModalityState.nonModal());
        });
    }

    private static String line(long pid, List<PortEntry> entries) {
        StringBuilder ports = new StringBuilder();
        for (PortEntry e : entries) {
            String port = Integer.toString(e.port());
            if ((", " + ports + ", ").contains(", " + port + ", ")) continue; // same port on IPv4 and IPv6
            if (ports.length() > 0) ports.append(", ");
            ports.append(port);
        }
        String name = entries.get(0).processName();
        return (name.isEmpty() ? "PID " + pid : name + " (PID " + pid + ")") + ", port " + ports;
    }
}
