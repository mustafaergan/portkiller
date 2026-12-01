package com.optona.portkiller;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.InputValidator;
import com.intellij.openapi.ui.Messages;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Tools | Kill Process on Port…: asks for a port number, shows who listens there and kills it after confirmation. */
public final class KillPortAction extends DumbAwareAction {

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
        e.getPresentation().setEnabled(e.getProject() != null);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        if (project == null) return;
        String input = Messages.showInputDialog(project, "Port number:", "Kill Process on Port", null, "8080",
                new InputValidator() {
                    @Override
                    public boolean checkInput(String text) {
                        return parsePort(text) > 0;
                    }

                    @Override
                    public boolean canClose(String text) {
                        return parsePort(text) > 0;
                    }
                });
        int port = parsePort(input);
        if (port <= 0) return;

        new Task.Backgroundable(project, "Looking for the process on port " + port, false) {
            private final List<PortEntry> matches = new ArrayList<>();
            private String error;

            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                try {
                    for (PortEntry entry : PortScanner.scan()) if (entry.port() == port) matches.add(entry);
                } catch (IOException ex) {
                    error = ex.getMessage();
                }
            }

            @Override
            public void onSuccess() {
                if (error != null) {
                    Messages.showErrorDialog(project, "Could not list the ports: " + error, "MyDebug Port Killer");
                } else if (matches.isEmpty()) {
                    Messages.showInfoMessage(project, "Nothing is listening on port " + port + ".", "MyDebug Port Killer");
                } else {
                    KillFlow.confirmAndKill(project, matches, () -> { });
                }
            }
        }.queue();
    }

    private static int parsePort(String text) {
        if (text == null) return -1;
        try {
            int port = Integer.parseInt(text.trim());
            return port >= 1 && port <= 65535 ? port : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
