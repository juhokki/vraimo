import { Router } from "express";
import { z } from "zod";
import { favoriteCategories } from "../db.js";
import { getCategories, providerKey, type Category } from "../xtream.js";

const router = Router();

const categoryIdSchema = z.string().min(1).max(50);

const normName = (name: string) => name.trim().toLowerCase();

async function currentCategories(): Promise<Category[] | null> {
  try {
    return await getCategories();
  } catch (err) {
    console.error("Favorites: could not load categories:", err);
    return null;
  }
}

/**
 * Favorites are stored per provider with the category's ID and name. They are matched to the current
 * category list by name first (survives the provider renumbering categories), then by ID (survives a
 * rename). Matched favorites are updated to the current ID and name; unmatched ones are kept in case
 * the category comes back. A provider seen for the first time starts with the other providers'
 * favorites that have a category of the same name.
 */
function resolve(categories: Category[]): string[] {
  const byId = new Map(categories.map((c) => [c.id, c]));
  const byName = new Map<string, Category[]>();
  for (const c of categories) {
    const key = normName(c.name);
    byName.set(key, [...(byName.get(key) ?? []), c]);
  }

  return favoriteCategories.transaction(() => {
    if (!favoriteCategories.isSeeded(providerKey)) {
      for (const fav of favoriteCategories.otherProviders(providerKey)) {
        const match = fav.name ? byName.get(normName(fav.name))?.[0] : undefined;
        if (match) favoriteCategories.add(providerKey, match.id, match.name, fav.createdAt);
      }
      favoriteCategories.markSeeded(providerKey);
    }

    const ids: string[] = [];
    for (const fav of favoriteCategories.forProvider(providerKey)) {
      const sameName = fav.name ? byName.get(normName(fav.name)) : undefined;
      const match = sameName?.find((c) => c.id === fav.categoryId) ?? sameName?.[0] ?? byId.get(fav.categoryId);
      if (!match) continue;
      if (match.id !== fav.categoryId || match.name !== fav.name) {
        favoriteCategories.relink(providerKey, fav.categoryId, match.id, match.name);
      }
      if (!ids.includes(match.id)) ids.push(match.id);
    }
    return ids;
  });
}

// Current category IDs of the favorites. Without the category list, falls back to the stored IDs.
router.get("/categories", async (_req, res) => {
  const categories = await currentCategories();
  res.json(categories ? resolve(categories) : favoriteCategories.forProvider(providerKey).map((f) => f.categoryId));
});

router.put("/categories/:id", async (req, res) => {
  const id = categoryIdSchema.parse(req.params.id);
  const name = (await currentCategories())?.find((c) => c.id === id)?.name ?? null;
  favoriteCategories.add(providerKey, id, name);
  res.status(204).end();
});

router.delete("/categories/:id", (req, res) => {
  favoriteCategories.remove(providerKey, categoryIdSchema.parse(req.params.id));
  res.status(204).end();
});

export default router;
