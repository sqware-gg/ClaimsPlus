package dev.claimsplus.menu;

import dev.claimsplus.claim.Claim;
import dev.claimsplus.claim.ClaimResult;
import dev.claimsplus.claim.ClaimService;
import dev.claimsplus.claim.LocationKey;
import dev.claimsplus.claim.TrustType;
import dev.claimsplus.util.Text;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

public final class ClaimMenuService implements Listener {
    private static final int SIZE = 27;

    private final ClaimService service;

    public ClaimMenuService(ClaimService service) {
        this.service = service;
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onAnchorInteract(PlayerInteractEvent event) {
        if (!service.config().claimMenuEnabled()
                || event.getAction() != Action.RIGHT_CLICK_BLOCK
                || (event.getHand() != null && event.getHand() != EquipmentSlot.HAND)) {
            return;
        }
        if (service.config().claimMenuSneakBypass() && event.getPlayer().isSneaking()) {
            return;
        }
        Block clicked = event.getClickedBlock();
        if (clicked == null) {
            return;
        }
        Claim claim = service.claimByAnchor(LocationKey.from(clicked)).orElse(null);
        if (claim == null) {
            return;
        }

        event.setCancelled(true);
        if (!event.getPlayer().hasPermission("claimsplus.info")) {
            service.send(event.getPlayer(), "no-permission", Map.of());
            return;
        }
        open(event.getPlayer(), claim);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMenuClick(InventoryClickEvent event) {
        Inventory topInventory = event.getView().getTopInventory();
        if (!(topInventory.getHolder() instanceof ClaimMenuHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        int rawSlot = event.getRawSlot();
        if (rawSlot < 0 || rawSlot >= topInventory.getSize()) {
            return;
        }
        Claim claim = service.claimById(holder.claimId()).orElse(null);
        if (claim == null) {
            player.closeInventory();
            service.send(player, "claim-not-found", Map.of("id", holder.claimId()));
            return;
        }
        handleClick(player, claim, rawSlot);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMenuDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof ClaimMenuHolder) {
            event.setCancelled(true);
        }
    }

    private void open(Player player, Claim claim) {
        ClaimMenuHolder holder = new ClaimMenuHolder(claim.id());
        Inventory inventory = Bukkit.createInventory(
                holder,
                SIZE,
                Text.component(service.config().claimMenuTitle())
        );
        holder.inventory(inventory);
        populate(player, claim, inventory);
        player.openInventory(inventory);
    }

    private void populate(Player player, Claim claim, Inventory inventory) {
        Map<String, String> placeholders = service.placeholders(claim);
        boolean manager = service.canManageClaim(player, claim);

        inventory.setItem(4, item(
                service.config().claimBlock(),
                "&aClaim " + shortId(claim.id()),
                List.of(
                        "&7Owner: &f" + placeholders.get("owner"),
                        "&7World: &f" + placeholders.get("world"),
                        "&7Tiles: &f" + placeholders.get("tiles"),
                        "&7Trusted: &f" + placeholders.get("trusted-count")
                )
        ));
        inventory.setItem(10, item(Material.PAPER, "&fClaim Info", List.of(
                "&7Send the full claim details",
                "&7to your chat."
        )));
        inventory.setItem(12, item(Material.SPYGLASS, "&aShow Border", List.of(
                "&7Temporarily highlights every tile",
                "&7in this connected claim group."
        )));
        inventory.setItem(14, item(Material.BOOK, "&bTrust List", List.of(
                "&7View players trusted in this",
                "&7connected claim group."
        )));
        inventory.setItem(16, item(Material.NAME_TAG, manager ? "&eTrust Commands" : "&7Trust Commands", List.of(
                manager ? "&7Shows the trust commands for this claim." : "&7Only owners or permission-trusted",
                manager ? "&7Use commands for precise player names." : "&7players can manage trust."
        )));

        inventory.setItem(20, publicTrustItem(claim, TrustType.ACCESS, Material.OAK_DOOR, "Public Access"));
        inventory.setItem(22, publicTrustItem(claim, TrustType.CONTAINER, Material.CHEST, "Public Containers"));
        inventory.setItem(24, publicTrustItem(claim, TrustType.BUILD, Material.DIAMOND_PICKAXE, "Public Build"));
    }

    private ItemStack publicTrustItem(Claim claim, TrustType type, Material material, String label) {
        boolean enabled = service.publicTrustEnabled(claim, type);
        return item(material, (enabled ? "&a" : "&c") + label, List.of(
                enabled ? "&7Currently enabled for public." : "&7Currently disabled for public.",
                "&8Use /" + commandFor(type) + " public",
                "&8Use /untrust public to clear public trust."
        ));
    }

    private void handleClick(Player player, Claim claim, int slot) {
        switch (slot) {
            case 10 -> {
                player.closeInventory();
                service.send(player, "info-claimed", service.placeholders(claim));
            }
            case 12 -> {
                player.closeInventory();
                service.send(player, service.showClaimBorder(player, claim));
            }
            case 14 -> {
                player.closeInventory();
                service.send(player, "trust-list", service.placeholders(claim));
            }
            case 16, 20, 22, 24 -> {
                player.closeInventory();
                if (!service.canManageClaim(player, claim)) {
                    service.send(player, "not-claim-owner", service.placeholders(claim));
                    return;
                }
                sendTrustHelp(player);
            }
            default -> {
            }
        }
    }

    private void sendTrustHelp(Player player) {
        service.send(player, "trust-help", Map.of());
        service.send(player, "claim-menu-command-hint", Map.of());
    }

    private ItemStack item(Material material, String name, List<String> lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(Text.component(name));
            List<net.kyori.adventure.text.Component> renderedLore = new ArrayList<>();
            for (String line : lore) {
                renderedLore.add(Text.component(line));
            }
            meta.lore(renderedLore);
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            item.setItemMeta(meta);
        }
        return item;
    }

    private String commandFor(TrustType type) {
        return switch (type) {
            case ACCESS -> "accesstrust";
            case CONTAINER -> "containertrust";
            case BUILD -> "trust";
            case PERMISSION -> "permissiontrust";
        };
    }

    private String shortId(String id) {
        return id.length() <= 8 ? id : id.substring(0, 8);
    }

    private static final class ClaimMenuHolder implements InventoryHolder {
        private final String claimId;
        private Inventory inventory;

        private ClaimMenuHolder(String claimId) {
            this.claimId = claimId;
        }

        private String claimId() {
            return claimId;
        }

        private void inventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
