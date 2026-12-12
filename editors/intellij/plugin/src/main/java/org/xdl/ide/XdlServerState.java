package org.xdl.ide;

import com.google.gson.JsonElement;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The XDL server of a project as the gates of its features read it: the server that the plugin started, and its
 * announcement. It reports the message of a gate that fails ({@code docs/specs/intellij-lsp4ij-plugin.md} §4.13).
 * {@link XdlServerConnectionProvider} records each start, and {@link XdlClientFeatures} each announcement. The gates
 * and their messages are {@link XdlServerFeatures}.
 */
@Service(Service.Level.PROJECT)
public final class XdlServerState {

    private static final Logger LOG = Logger.getInstance(XdlServerState.class);

    private final Project project;

    /** The server that the plugin started last in the project, or null before the first start. */
    private volatile @Nullable XdlServerFeatures.Origin origin;

    /**
     * The entries of the last announcement. {@link #started} empties them, so that a start does not keep the
     * announcement of the server before it.
     */
    private volatile @NotNull Map<String, JsonElement> announced = Map.of();

    /**
     * The features whose gate has reported its message.
     *
     * <p>Deliberate: {@link #started} does not clear it, and each gate reports once while the project is open, whatever
     * server runs. A restart of the server, after a crash or from the LSP console, would otherwise show again a balloon
     * that the user has seen in this project.
     */
    private final Set<XdlServerFeatures.Feature> reported = ConcurrentHashMap.newKeySet();

    public XdlServerState(@NotNull Project project) {
        this.project = project;
    }

    public static @NotNull XdlServerState of(@NotNull Project project) {
        return project.getService(XdlServerState.class);
    }

    void started(@NotNull XdlServerFeatures.Origin origin) {
        this.origin = origin;
        this.announced = Map.of();
    }

    /**
     * Records the announcement in {@code experimental}, the {@code capabilities.experimental} of the server's answer
     * to {@code initialize}. Reports the message of each gate that the announcement fails, unless that gate has
     * reported it already ({@link XdlServerFeatures#report}).
     */
    void initialized(@Nullable Object experimental) {
        Map<String, JsonElement> entries = XdlServerFeatures.announced(experimental);
        announced = entries;
        LOG.info("xdl-lsp features: " + entries);
        XdlServerFeatures.Origin current = origin;
        for (XdlServerFeatures.Feature feature : XdlServerFeatures.Feature.values()) {
            String message = XdlServerFeatures.unsupportedIn(feature, entries, current);
            if (message == null || !reported.add(feature)) {
                continue;
            }
            LOG.info(message);
            if (XdlServerFeatures.report(feature, current) == XdlServerFeatures.Report.NOTICE) {
                NotificationGroupManager.getInstance()
                    .getNotificationGroup(XdlLanguageServerFactory.NOTIFICATION_GROUP)
                    .createNotification("XDL language server", StringUtil.escapeXmlEntities(message), NotificationType.INFORMATION)
                    .notify(project);
            }
        }
    }

    /**
     * Whether the last announcement holds {@code feature} at the version of the plugin. It is false from a start of the
     * server to the next announcement.
     */
    public boolean serves(@NotNull XdlServerFeatures.Feature feature) {
        return XdlServerFeatures.statusIn(announced, feature) == XdlServerFeatures.Status.SERVED;
    }

    /**
     * The message of the gate of {@code feature} for the announcement in {@code experimental}, or null when the gate
     * passes; see {@link XdlServerFeatures#unsupportedIn}. The message names the server that the plugin started last.
     */
    public @Nullable String unsupported(@NotNull XdlServerFeatures.Feature feature, @Nullable Object experimental) {
        return XdlServerFeatures.unsupported(feature, experimental, origin);
    }
}
