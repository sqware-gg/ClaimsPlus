package dev.claimsplus.display;

import dev.claimsplus.claim.Claim;
import dev.claimsplus.config.ClaimsPlusConfig;
import dev.claimsplus.util.Text;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

public final class ClaimDisplayService implements Listener {
    private static final String NATIVE_TAG = "ClaimsPlusDisplay";
    private static final String DECENT_PLUGIN = "DecentHolograms";

    private final JavaPlugin plugin;
    private final ClaimsPlusConfig config;
    private final Function<Claim, Map<String, String>> placeholders;
    private final Supplier<Collection<Claim>> claims;
    private final Map<String, UUID> nativeDisplays = new HashMap<>();
    private final Map<String, String> decentHolograms = new HashMap<>();
    private boolean warnedMissingDecent;
    private boolean warnedInvalidProvider;
    private boolean warnedDecentError;

    public ClaimDisplayService(JavaPlugin plugin, ClaimsPlusConfig config,
                               Function<Claim, Map<String, String>> placeholders,
                               Supplier<Collection<Claim>> claims) {
        this.plugin = plugin;
        this.config = config;
        this.placeholders = placeholders;
        this.claims = claims;
    }

    public void refreshAll(Collection<Claim> currentClaims) {
        if (!config.claimDisplayEnabled()) {
            clear();
            return;
        }

        Set<String> activeIds = new HashSet<>();
        for (Claim claim : currentClaims) {
            activeIds.add(claim.id());
        }
        removeStaleNativeDisplays(activeIds);
        removeStaleDecentHolograms(activeIds);

        for (Claim claim : currentClaims) {
            showOrUpdate(claim);
        }
    }

    public void showOrUpdate(Claim claim) {
        if (claim == null) {
            return;
        }
        Provider provider = selectedProvider();
        if (provider == Provider.NONE) {
            remove(claim);
            return;
        }
        Location location = displayLocation(claim);
        if (location == null || !isChunkLoaded(location)) {
            return;
        }

        if (provider == Provider.DECENT_HOLOGRAMS) {
            try {
                showOrUpdateDecentHologram(claim, location);
                removeNativeDisplay(claim.id());
                return;
            } catch (ReflectiveOperationException | RuntimeException e) {
                warnDecentFailure(e);
            }
        }

        showOrUpdateNativeDisplay(claim, location);
        if (decentHolograms.containsKey(claim.id())) {
            removeDecentHologram(claim.id());
        }
    }

    public void remove(Claim claim) {
        if (claim == null) {
            return;
        }
        removeNativeDisplay(claim.id());
        removeDecentHologram(claim.id());
    }

    public void clear() {
        for (UUID uuid : nativeDisplays.values()) {
            Entity entity = Bukkit.getEntity(uuid);
            if (entity != null) {
                entity.remove();
            }
        }
        nativeDisplays.clear();
        removeLoadedNativeDisplays();

        for (String claimId : List.copyOf(decentHolograms.keySet())) {
            removeDecentHologram(claimId);
        }
        decentHolograms.clear();
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        if (!config.claimDisplayEnabled()) {
            return;
        }
        String world = event.getWorld().getName();
        int chunkX = event.getChunk().getX();
        int chunkZ = event.getChunk().getZ();
        for (Claim claim : claims.get()) {
            if (!claim.anchor().world().equals(world)) {
                continue;
            }
            if ((claim.anchor().x() >> 4) == chunkX && (claim.anchor().z() >> 4) == chunkZ) {
                showOrUpdate(claim);
            }
        }
    }

    private void showOrUpdateNativeDisplay(Claim claim, Location location) {
        TextDisplay display = nativeDisplay(claim.id());
        if (display == null) {
            display = location.getWorld().spawn(location, TextDisplay.class);
            nativeDisplays.put(claim.id(), display.getUniqueId());
        } else {
            display.teleport(location);
        }
        configureNativeDisplay(display, claim);
    }

    private TextDisplay nativeDisplay(String claimId) {
        UUID uuid = nativeDisplays.get(claimId);
        if (uuid == null) {
            return null;
        }
        Entity entity = Bukkit.getEntity(uuid);
        if (entity instanceof TextDisplay display && entity.isValid()) {
            return display;
        }
        nativeDisplays.remove(claimId);
        return null;
    }

    private void configureNativeDisplay(TextDisplay display, Claim claim) {
        display.addScoreboardTag(NATIVE_TAG);
        display.setPersistent(false);
        display.setGravity(false);
        display.setInvulnerable(true);
        display.setSilent(true);
        display.setBillboard(Display.Billboard.CENTER);
        display.setViewRange(config.claimDisplayViewRangeBlocks());
        display.setLineWidth(config.claimDisplayLineWidth());
        display.setShadowed(config.claimDisplayShadowed());
        display.setSeeThrough(config.claimDisplaySeeThrough());
        display.setAlignment(TextDisplay.TextAlignment.CENTER);
        if (config.claimDisplayBackgroundColor() == null) {
            display.setDefaultBackground(true);
        } else {
            display.setDefaultBackground(false);
            display.setBackgroundColor(config.claimDisplayBackgroundColor());
        }
        display.text(renderNativeText(claim));
    }

    private void showOrUpdateDecentHologram(Claim claim, Location location) throws ReflectiveOperationException {
        Class<?> apiClass = decentApiClass();
        String name = decentHologramName(claim.id());
        Object hologram = invokeStatic(apiClass, "getHologram", new Class<?>[]{String.class}, name);
        List<String> lines = renderLegacyLines(claim);
        if (hologram == null) {
            hologram = invokeStatic(apiClass, "createHologram",
                    new Class<?>[]{String.class, Location.class, boolean.class, List.class},
                    name, location, false, lines);
        } else {
            invokeCompatibleStatic(apiClass, "setHologramLines", hologram, lines);
        }
        if (hologram != null) {
            decentHolograms.put(claim.id(), name);
        }
    }

    private Component renderNativeText(Claim claim) {
        return Text.component(String.join("\n", renderLines(claim)));
    }

    private List<String> renderLegacyLines(Claim claim) {
        List<String> lines = new ArrayList<>();
        for (String line : renderLines(claim)) {
            lines.add(Text.color(line));
        }
        return lines;
    }

    private List<String> renderLines(Claim claim) {
        Map<String, String> values = placeholders.apply(claim);
        List<String> rendered = new ArrayList<>();
        for (String line : config.claimDisplayLines()) {
            rendered.add(Text.render(line, values));
        }
        if (rendered.isEmpty()) {
            rendered.add("&#2ECC71{owner}'s Claim".replace("{owner}", claim.ownerName()));
        }
        return rendered;
    }

    private Location displayLocation(Claim claim) {
        World world = Bukkit.getWorld(claim.anchor().world());
        if (world == null) {
            return null;
        }
        return new Location(
                world,
                claim.anchor().x() + 0.5D,
                claim.anchor().y() + config.claimDisplayYOffset(),
                claim.anchor().z() + 0.5D
        );
    }

    private boolean isChunkLoaded(Location location) {
        return location.getWorld() != null
                && location.getWorld().isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4);
    }

    private Provider selectedProvider() {
        if (!config.claimDisplayEnabled()) {
            return Provider.NONE;
        }
        String provider = config.claimDisplayProvider().toLowerCase(Locale.ROOT);
        return switch (provider) {
            case "off", "none", "disabled" -> Provider.NONE;
            case "native", "textdisplay", "text-display" -> Provider.NATIVE;
            case "decentholograms", "decent-holograms", "dh" -> decentAvailable()
                    ? Provider.DECENT_HOLOGRAMS
                    : missingDecentFallback();
            case "auto" -> decentAvailable() ? Provider.DECENT_HOLOGRAMS : Provider.NATIVE;
            default -> invalidProviderFallback(provider);
        };
    }

    private Provider missingDecentFallback() {
        if (!warnedMissingDecent) {
            plugin.getLogger().warning("claim-display.provider is DecentHolograms, but DecentHolograms is not enabled. Using native TextDisplay instead.");
            warnedMissingDecent = true;
        }
        return Provider.NATIVE;
    }

    private Provider invalidProviderFallback(String provider) {
        if (!warnedInvalidProvider) {
            plugin.getLogger().warning("Invalid claim-display.provider '" + provider + "'. Using auto provider selection.");
            warnedInvalidProvider = true;
        }
        return decentAvailable() ? Provider.DECENT_HOLOGRAMS : Provider.NATIVE;
    }

    private boolean decentAvailable() {
        Plugin decent = plugin.getServer().getPluginManager().getPlugin(DECENT_PLUGIN);
        return decent != null && decent.isEnabled();
    }

    private Class<?> decentApiClass() throws ClassNotFoundException {
        Plugin decent = plugin.getServer().getPluginManager().getPlugin(DECENT_PLUGIN);
        ClassLoader loader = decent == null ? plugin.getClass().getClassLoader() : decent.getClass().getClassLoader();
        return Class.forName("eu.decentsoftware.holograms.api.DHAPI", true, loader);
    }

    private Object invokeStatic(Class<?> type, String method, Class<?>[] parameterTypes, Object... args)
            throws ReflectiveOperationException {
        return type.getMethod(method, parameterTypes).invoke(null, args);
    }

    private void invokeCompatibleStatic(Class<?> apiClass, String method, Object hologram, List<String> lines)
            throws ReflectiveOperationException {
        for (Method candidate : apiClass.getMethods()) {
            Class<?>[] parameters = candidate.getParameterTypes();
            if (!candidate.getName().equals(method)
                    || parameters.length != 2
                    || !parameters[0].isInstance(hologram)
                    || !List.class.isAssignableFrom(parameters[1])) {
                continue;
            }
            candidate.invoke(null, hologram, lines);
            return;
        }
        throw new NoSuchMethodException(apiClass.getName() + "." + method);
    }

    private void removeNativeDisplay(String claimId) {
        UUID uuid = nativeDisplays.remove(claimId);
        if (uuid == null) {
            return;
        }
        Entity entity = Bukkit.getEntity(uuid);
        if (entity != null) {
            entity.remove();
        }
    }

    private void removeDecentHologram(String claimId) {
        String name = decentHolograms.remove(claimId);
        if (name == null) {
            name = decentHologramName(claimId);
        }
        try {
            Class<?> apiClass = decentApiClass();
            if (invokeRemoveHologram(apiClass, name)) {
                return;
            }
            Object hologram = invokeStatic(apiClass, "getHologram", new Class<?>[]{String.class}, name);
            if (hologram != null) {
                invokeNoArg(hologram, "delete");
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }

    private boolean invokeRemoveHologram(Class<?> apiClass, String name) throws ReflectiveOperationException {
        for (Method candidate : apiClass.getMethods()) {
            Class<?>[] parameters = candidate.getParameterTypes();
            if (candidate.getName().equals("removeHologram")
                    && parameters.length == 1
                    && parameters[0] == String.class) {
                candidate.invoke(null, name);
                return true;
            }
        }
        return false;
    }

    private void invokeNoArg(Object target, String method) throws ReflectiveOperationException {
        target.getClass().getMethod(method).invoke(target);
    }

    private void removeLoadedNativeDisplays() {
        for (World world : Bukkit.getWorlds()) {
            for (TextDisplay display : world.getEntitiesByClass(TextDisplay.class)) {
                if (display.getScoreboardTags().contains(NATIVE_TAG)) {
                    display.remove();
                }
            }
        }
    }

    private void removeStaleNativeDisplays(Set<String> activeIds) {
        for (String claimId : List.copyOf(nativeDisplays.keySet())) {
            if (!activeIds.contains(claimId)) {
                removeNativeDisplay(claimId);
            }
        }
    }

    private void removeStaleDecentHolograms(Set<String> activeIds) {
        for (String claimId : List.copyOf(decentHolograms.keySet())) {
            if (!activeIds.contains(claimId)) {
                removeDecentHologram(claimId);
            }
        }
    }

    private String decentHologramName(String claimId) {
        return "claimsplus_" + claimId.replace("-", "_");
    }

    private void warnDecentFailure(Exception exception) {
        if (warnedDecentError) {
            return;
        }
        plugin.getLogger().warning("Could not update DecentHolograms claim display. Falling back to native TextDisplay. "
                + exception.getClass().getSimpleName() + ": " + exception.getMessage());
        warnedDecentError = true;
    }

    private enum Provider {
        NONE,
        NATIVE,
        DECENT_HOLOGRAMS
    }
}
