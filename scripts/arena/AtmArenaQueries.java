package fastdfuprobe.atm;

import java.util.ArrayList;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;

/**
 * Exercise the client's real crafting lookup after all timing and JEI checks.
 * Synthetic inputs only. No inventory, player or recipe mutation, no packets.
 * Compiled into a separate observer for isolated trace runs, never a mod JAR.
 */
final class AtmArenaQueries {
    private AtmArenaQueries() {}
    static String check(Level level) {
        if (!level.isClientSide() || !Boolean.getBoolean("fastdfucodecs.verifyRecipeArena"))
            throw new IllegalStateException("Use an isolated client with recipe verification");
        Item[][] tests={
            {Items.OAK_LOG}, {Items.SPRUCE_LOG}, {Items.BIRCH_LOG}, {Items.IRON_BLOCK},
            {Items.GOLD_BLOCK}, {Items.DIAMOND_BLOCK}, {Items.WHEAT}, {Items.COAL},
            {Items.OAK_PLANKS,Items.OAK_PLANKS}, {Items.STICK,Items.COAL},
            {Items.SUGAR_CANE,Items.SUGAR_CANE,Items.SUGAR_CANE},
            {Items.OAK_PLANKS,Items.OAK_PLANKS,Items.OAK_PLANKS,Items.OAK_PLANKS},
            {Items.COBBLESTONE,Items.COBBLESTONE,Items.COBBLESTONE,Items.COBBLESTONE},
            {Items.WHEAT,Items.WHEAT,Items.WHEAT,Items.WHEAT,Items.WHEAT,Items.WHEAT,Items.WHEAT,Items.WHEAT,Items.WHEAT},
            {Items.REDSTONE,Items.GOLD_INGOT,Items.IRON_INGOT,Items.STICK,Items.BOOK,Items.DIAMOND},
            {Items.COAL,Items.STICK}
        };
        int lookups=0,slots=0,matched=0;
        for(var items:tests){
            var stacks=new ArrayList<ItemStack>();
            for(Item item:items)stacks.add(new ItemStack(item));
            int width=items.length==4?2:items.length%3==0?3:1;
            var input=CraftingInput.of(width,items.length/width,stacks);
            if(level.getRecipeManager().getRecipeFor(RecipeType.CRAFTING,input,level).isPresent())matched++;
            lookups++;
            slots+=items.length;
        }
        if(matched==0 || matched==lookups)throw new AssertionError("Missing crafting coverage");
        return "arena_queries lookups="+lookups+" slots="+slots+" matched="+matched;
    }
}
