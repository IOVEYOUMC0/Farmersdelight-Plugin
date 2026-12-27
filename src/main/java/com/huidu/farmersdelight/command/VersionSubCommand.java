package com.huidu.farmersdelight.command;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.FarmersDelightApi;
import com.huidu.farmersdelight.startup.StartupVersionBanner;
import io.papermc.paper.ServerBuildInfo;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.io.InputStream;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Pattern;

import static com.huidu.farmersdelight.command.CommandSupport.*;

final class VersionSubCommand extends SubCommand {
    private static final String HOME = "https://github.com/IOVEYOUMC0/Farmersdelight-Plugin";
    private static final Pattern TOKEN = Pattern.compile("[a-zA-Z0-9_][a-zA-Z0-9_.+~-]{0,79}");
    private static final Pattern FEATURE_ID = Pattern.compile("[a-z0-9][a-z0-9-]{0,63}");
    private static final Pattern PRIVATE = Pattern.compile(
            "(?:[0-9]{1,3}\\.){3}[0-9]{1,3}|(?i)[0-9a-f]{8}-?(?:[0-9a-f]{4}-?){3}[0-9a-f]{12}|(?i)password|secret|token|jdbc");
    private final FarmersDelightPlugin plugin;
    private final Build build;

    record Build(String version, String number, String commit, String channel) {
        static Build load(String version, InputStream stream) {
            Properties props = new Properties();
            try (stream) {
                if (stream != null) props.load(stream);
            } catch (IOException | IllegalArgumentException unreadable) {
                props.clear();
            }
            if (!version.equals(props.getProperty("version"))) props.clear();
            return new Build(version, props.getProperty("build", "local"), props.getProperty("commit", "unknown"),
                    props.getProperty("channel", "unknown"));
        }
    }

    record Environment(String minecraft, String brand, String serverVersion, String java,
                       String craftEngine, int revision, List<AddonReport> addons) {
        Environment {
            addons = addons.stream().sorted(Comparator.comparing(AddonReport::state)).toList();
        }
    }

    VersionSubCommand(FarmersDelightPlugin plugin) {
        this(plugin, Build.load(plugin.getPluginMeta().getVersion(),
                plugin.getResource("META-INF/farmersdelight/build.properties")));
    }

    VersionSubCommand(FarmersDelightPlugin plugin, Build build) {
        super("version", List.of("ver"), null, "command.help_version");
        this.plugin = plugin;
        this.build = build;
    }

    @Override
    void execute(CommandSender sender, String label, String[] args) {
        boolean admin = sender.hasPermission(ADMIN_PERMISSION);
        int page = page(sender, args, 1);
        if (page < 0 || (!admin && args.length > 1)) {
            send(sender, message(sender, "command.version_usage"));
            return;
        }
        show(sender, build, admin ? environment() : null, page);
    }

    private Environment environment() {
        ServerBuildInfo server = ServerBuildInfo.buildInfo();
        return new Environment(server.minecraftVersionId(), server.brandName(),
                server.asString(ServerBuildInfo.StringRepresentation.VERSION_SIMPLE),
                System.getProperty("java.version", "unknown"), plugin.resolveCraftEngineVersion(),
                FarmersDelightApi.get().apiVersion(), AddonReport.collect(plugin));
    }

    static void show(CommandSender sender, Build build, Environment env, int page) {
        send(sender, message(sender, "command.version_title", Map.of("version", build.version(), "channel", build.channel())));
        if (env == null) return;
        send(sender, message(sender, "command.version_build", Map.of("build", build.number(), "commit", build.commit(),
                "api", env.revision())));
        send(sender, message(sender, "command.version_server", Map.of("mc", env.minecraft(), "brand", env.brand(),
                "server", env.serverVersion())));
        send(sender, message(sender, "command.version_platform", Map.of("java", env.java(),
                "ce", env.craftEngine() == null ? StartupVersionBanner.UNKNOWN : env.craftEngine(),
                "min", StartupVersionBanner.MINIMUM_CRAFT_ENGINE)));
        AddonReport.Summary summary = AddonReport.Summary.of(env.addons());
        send(sender, message(sender, "command.version_addons", summary.placeholders(summary.enabled())));
        sendPage(sender, env.addons(), page, "/fd version ", addon -> addonLine(sender, addon));
        if (sender instanceof Player) {
            send(sender, Component.empty().append(action(sender, "command.copy_report").clickEvent(ClickEvent.copyToClipboard(diagnostic(build, env))))
                    .appendSpace().append(button(sender, "command.open_stats", "/fd stats", false))
                    .appendSpace().append(action(sender, "command.homepage").clickEvent(ClickEvent.openUrl(HOME))));
        } else {
            send(sender, Component.text("/fd stats  " + HOME));
        }
    }

    private static Component addonLine(CommandSender sender, AddonReport addon) {
        Component template = message(sender, switch (addon.state()) {
            case REGISTERED -> "command.version_registered";
            case DEPENDENCY -> "command.version_dependency";
            case DISABLED -> "command.version_disabled";
        });
        Component state = switch (addon.compatibility()) {
            case COMPATIBLE -> message(sender, "command.version_features");
            case MISSING_API -> missingApi(sender, addon);
            case UNKNOWN -> message(sender, "command.version_unverified");
        };
        Component row = fill(template, Map.of("name", addon.name(), "version", addon.version(), "state", state));
        // Custom translations may already include the old inline status.
        if (plain(template).contains("{state}")) return row;
        Component field = message(sender, "command.version_compatibility", Map.of("state", state));
        if (!(sender instanceof Player) || addon.compatibility() == AddonReport.Compatibility.MISSING_API) {
            return row.appendSpace().append(field);
        }
        return row.hoverEvent(field);
    }

    private static Component missingApi(CommandSender sender, AddonReport addon) {
        Component warning = message(sender, "command.version_missing_features");
        if (addon.missingRevision() > 0) {
            return warning.appendSpace().append(message(sender, "command.version_required_revision",
                    Map.of("revision", addon.missingRevision())));
        }
        String id = addon.missingFeature();
        if (id == null || !FEATURE_ID.matcher(id).matches() || PRIVATE.matcher(id).find()) return warning;
        return warning.appendSpace().append(message(sender, "command.version_required_feature", Map.of("feature", id)));
    }

    // Fixed fields only. Do not serialize chat, command arguments, player data or third-party status lines.
    static String diagnostic(Build build, Environment env) {
        var text = new StringBuilder("FarmersDelight ").append(token(build.version()))
                .append(" (").append(token(build.channel())).append(") build=").append(token(build.number()))
                .append(" commit=").append(token(build.commit())).append(" API=").append(env.revision())
                .append("\nMinecraft ").append(token(env.minecraft())).append(" / ").append(token(env.brand()))
                .append(' ').append(token(env.serverVersion())).append(" / Java ").append(token(env.java()))
                .append("\nCraftEngine ").append(token(env.craftEngine())).append(" min=").append(StartupVersionBanner.MINIMUM_CRAFT_ENGINE);
        for (AddonReport addon : env.addons()) {
            if (text.length() > 7600) {
                text.append("\n...");
                break;
            }
            text.append('\n').append(token(addon.name())).append(' ').append(token(addon.version()))
                    .append(" state=").append(normalize(addon.state().name()))
                    .append(" compatibility=").append(normalize(addon.compatibility().name()));
        }
        return text.toString();
    }

    private static String token(String value) {
        return value != null && !value.startsWith("/") && TOKEN.matcher(value).matches()
                && !PRIVATE.matcher(value).find() ? value : "unknown";
    }

    @Override
    List<String> tabComplete(CommandSender sender, String[] args) {
        return List.of();
    }
}
