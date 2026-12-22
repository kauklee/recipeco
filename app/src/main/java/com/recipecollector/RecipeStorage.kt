package com.recipecollector

import android.content.SharedPreferences
import android.graphics.Color as AndroidColor
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.Locale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

internal data class FoodCategory(val name: String, val tint: Color, val emoji: String)
internal data class IngredientSection(val name: String, val lines: List<String>)
internal data class Recipe(
    val title: String,
    val category: String,
    val time: String,
    val servings: Int,
    val sections: List<IngredientSection>,
    val steps: List<String>,
    val notes: String = "",
    val photoUri: String = "",
    val id: String = java.util.UUID.randomUUID().toString()
)

internal val defaultCategories = listOf(
    FoodCategory("Chicken", Color(0xFFF1D9C2), "🍗"),
    FoodCategory("Fish", Color(0xFFD6E9E5), "🐟"),
    FoodCategory("Noodles", Color(0xFFF3E5B9), "🍜"),
    FoodCategory("Chinese", Color(0xFFE7DCEB), "🥢"),
    FoodCategory("Default", Color(0xFFDDE6C9), "🍽️")
)

internal val initialRecipes = listOf(
    Recipe("Honey garlic chicken", "Chicken", "30 min", 4,
        listOf(IngredientSection("For the chicken", listOf("1 lb boneless chicken thighs", "1 tbsp olive oil", "Salt and black pepper")), IngredientSection("For the sauce", listOf("3 tbsp honey", "2 tbsp soy sauce", "3 cloves garlic, minced", "1 tsp rice vinegar"))),
        listOf("Pat chicken dry and season with salt and pepper.", "Sear in a hot skillet with oil until golden, 5–6 minutes per side.", "Whisk sauce ingredients together and pour into the skillet.", "Simmer until glossy and the chicken is cooked through. Serve warm."), "Great with steamed rice and scallions."),
    Recipe("Creamy lemon salmon", "Fish", "25 min", 2,
        listOf(IngredientSection("For the salmon", listOf("2 salmon fillets", "1 tbsp olive oil", "½ tsp sea salt")), IngredientSection("For the lemon cream", listOf("½ cup cream", "1 lemon, zested and juiced", "1 tbsp fresh dill"))),
        listOf("Season salmon and sear skin-side down until crisp.", "Turn and cook gently until just opaque.", "Add cream, lemon and dill; simmer briefly.", "Spoon sauce over salmon and serve.")),
    Recipe("Sesame ginger noodles", "Noodles", "20 min", 3,
        listOf(IngredientSection("Noodles", listOf("8 oz noodles", "1 cup shredded cabbage", "2 scallions")), IngredientSection("Sesame dressing", listOf("2 tbsp sesame oil", "1 tbsp soy sauce", "1 tbsp grated ginger", "1 tsp chili crisp"))),
        listOf("Cook noodles according to the package and drain.", "Whisk the dressing in a large bowl.", "Toss noodles and cabbage in the dressing.", "Top with scallions and sesame seeds.")),
    Recipe("Weeknight fried rice", "Chinese", "18 min", 4,
        listOf(IngredientSection("For the rice", listOf("3 cups cold cooked rice", "2 eggs, lightly beaten", "1 cup mixed vegetables")), IngredientSection("To finish", listOf("2 tbsp soy sauce", "1 tsp sesame oil", "2 scallions, sliced"))),
        listOf("Scramble eggs in a hot wok; set aside.", "Stir-fry vegetables until tender-crisp.", "Add rice and let it sit briefly to crisp, then toss.", "Fold in eggs, soy sauce, sesame oil and scallions."))
)

internal fun loadCategories(preferences: SharedPreferences): List<FoodCategory> {
    val raw = preferences.getString("categories", null) ?: return defaultCategories
    return runCatching {
        val saved = JSONArray(raw).let { array -> (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            val color = AndroidColor.parseColor(item.getString("color"))
            FoodCategory(item.getString("name"), Color(color), item.optString("emoji", "🍽️"))
        } }
        if (saved.any { it.name.equals("Default", ignoreCase = true) }) saved
        else saved + defaultCategories.last()
    }.getOrDefault(defaultCategories)
}


internal fun saveCategories(preferences: SharedPreferences, categories: List<FoodCategory>) {
    val array = JSONArray()
    categories.forEach { category ->
        array.put(JSONObject().put("name", category.name).put("color", String.format(Locale.US, "#%08X", category.tint.toArgb())).put("emoji", category.emoji))
    }
    preferences.edit().putString("categories", array.toString()).apply()
}

internal fun loadRecipes(preferences: SharedPreferences): List<Recipe> {
    val raw = preferences.getString("recipes", null) ?: return initialRecipes
    return runCatching {
        JSONArray(raw).let { array -> (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            val sectionsJson = item.getJSONArray("sections")
            val sections = (0 until sectionsJson.length()).map { sectionIndex ->
                val section = sectionsJson.getJSONObject(sectionIndex)
                val lines = section.getJSONArray("lines")
                IngredientSection(section.getString("name"), (0 until lines.length()).map(lines::getString))
            }
            val stepsJson = item.getJSONArray("steps")
            Recipe(item.getString("title"), item.getString("category"), item.optString("time"), item.optInt("servings", 2), sections,
                (0 until stepsJson.length()).map(stepsJson::getString), item.optString("notes"), item.optString("photoUri"), item.optString("id").ifBlank { java.util.UUID.randomUUID().toString() })
        } }
    }.getOrDefault(initialRecipes)
}

internal fun saveRecipes(preferences: SharedPreferences, recipes: List<Recipe>) {
    val array = JSONArray()
    recipes.forEach { recipe ->
        val sections = JSONArray()
        recipe.sections.forEach { section -> sections.put(JSONObject().put("name", section.name).put("lines", JSONArray(section.lines))) }
        array.put(JSONObject().put("title", recipe.title).put("category", recipe.category)
            .put("time", recipe.time).put("servings", recipe.servings).put("sections", sections).put("steps", JSONArray(recipe.steps))
            .put("notes", recipe.notes).put("photoUri", recipe.photoUri).put("id", recipe.id))
    }
    preferences.edit().putString("recipes", array.toString()).apply()
}

internal data class RecipeTextExport(val recipe: Recipe, val category: FoodCategory, val photoFile: String = "")

private fun escapeText(value: String): String = value.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A").replace("=", "%3D")
private fun unescapeText(value: String): String = value.replace("%3D", "=", true).replace("%0A", "\n", true).replace("%0D", "\r", true).replace("%25", "%", true)

internal fun exportRecipeText(recipe: Recipe, category: FoodCategory?, clearPhotoUri: Boolean = false, photoFile: String = ""): String = buildString {
    appendLine("RECIPE COLLECTOR TEXT EXPORT")
    appendLine("[Metadata]")
    appendLine("formatVersion=1")
    appendLine("exportedAt=${Instant.now()}")
    appendLine("app=Recipe Collector")
    appendLine("[Category]")
    appendLine("name=${escapeText(category?.name ?: recipe.category)}")
    appendLine("color=${category?.let { String.format(Locale.US, "#%08X", it.tint.toArgb()) } ?: "#FFDDE6C9"}")
    appendLine("emoji=${escapeText(category?.emoji ?: "🍽️")}")
    appendLine("[Recipe]")
    appendLine("title=${escapeText(recipe.title)}")
    appendLine("category=${escapeText(recipe.category)}")
    appendLine("cookingTime=${escapeText(recipe.time)}")
    appendLine("servings=${recipe.servings}")
    appendLine("notes=${escapeText(recipe.notes)}")
    appendLine("photoUri=${escapeText(if (clearPhotoUri) "" else recipe.photoUri)}")
    appendLine("photoFile=${escapeText(photoFile)}")
    recipe.sections.forEachIndexed { sectionIndex, section ->
        appendLine("[Ingredient Section ${sectionIndex + 1}]")
        appendLine("name=${escapeText(section.name)}")
        appendLine("count=${section.lines.size}")
        section.lines.forEachIndexed { lineIndex, line -> appendLine("item.${lineIndex + 1}=${escapeText(line)}") }
    }
    appendLine("[Directions]")
    appendLine("count=${recipe.steps.size}")
    recipe.steps.forEachIndexed { stepIndex, step -> appendLine("step.${stepIndex + 1}=${escapeText(step)}") }
    appendLine("[End]")
}

internal fun importRecipeText(text: String): RecipeTextExport {
    val groups = linkedMapOf<String, MutableMap<String, String>>()
    var current = ""
    text.lineSequence().forEach { line ->
        val trimmed = line.trimEnd('\r')
        if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            current = trimmed.substring(1, trimmed.length - 1)
            groups.getOrPut(current) { linkedMapOf() }
        } else if (current.isNotEmpty()) {
            val separator = trimmed.indexOf('=')
            if (separator >= 0) groups.getOrPut(current) { linkedMapOf() }[trimmed.substring(0, separator)] = unescapeText(trimmed.substring(separator + 1))
        }
    }
    require(groups.containsKey("Recipe")) { "This file is not a Recipe Collector recipe export." }
    val recipeFields = groups.getValue("Recipe")
    val categoryFields = groups["Category"].orEmpty()
    val categoryName = recipeFields["category"].orEmpty().ifBlank { categoryFields["name"].orEmpty().ifBlank { "Default" } }
    val sections = groups.filterKeys { it.startsWith("Ingredient Section ") }.values.map { fields ->
        val count = fields["count"]?.toIntOrNull() ?: fields.keys.count { it.startsWith("item.") }
        IngredientSection(fields["name"].orEmpty().ifBlank { "Ingredients" }, (1..count).mapNotNull { fields["item.$it"] })
    }
    val directionFields = groups["Directions"].orEmpty()
    val stepCount = directionFields["count"]?.toIntOrNull() ?: directionFields.keys.count { it.startsWith("step.") }
    val recipe = Recipe(
        title = recipeFields["title"].orEmpty().ifBlank { "Imported recipe" },
        category = categoryName,
        time = recipeFields["cookingTime"].orEmpty(),
        servings = recipeFields["servings"]?.toIntOrNull() ?: 2,
        sections = sections,
        steps = (1..stepCount).mapNotNull { directionFields["step.$it"] },
        notes = recipeFields["notes"].orEmpty(),
        photoUri = recipeFields["photoUri"].orEmpty()
    )
    val categoryColor = runCatching { Color(AndroidColor.parseColor(categoryFields["color"] ?: "#FFDDE6C9")) }.getOrDefault(Color(0xFFDDE6C9))
    val emoji = categoryFields["emoji"].orEmpty().ifBlank { "🍽️" }
    return RecipeTextExport(recipe, FoodCategory(categoryName, categoryColor, emoji), recipeFields["photoFile"].orEmpty())
}

internal fun normalizeArchivePath(path: String): String =
    path.replace('\\', '/')
        .split('/')
        .filter { it.isNotEmpty() && it != "." }
        .joinToString("/")

internal fun isRecipeArchiveEntry(entryName: String): Boolean {
    val normalized = normalizeArchivePath(entryName)
    if (normalized.isEmpty()) return false
    val segments = normalized.split('/')
    if (segments.any { it == "__MACOSX" }) return false
    val fileName = segments.last()
    if (fileName.startsWith("._")) return false
    if (fileName.equals("README.txt", ignoreCase = true)) return false
    if (fileName.endsWith(".recipe.txt", ignoreCase = true)) return true
    val inRecipesFolder = segments.dropLast(1).any { it.equals("recipes", ignoreCase = true) }
    return inRecipesFolder && fileName.endsWith(".txt", ignoreCase = true)
}

internal fun resolveArchivePhotoPath(
    recipeEntryName: String,
    photoFile: String,
    availableEntries: Set<String>
): String? {
    if (photoFile.isBlank()) return null
    val rawPhotoPath = photoFile.replace('\\', '/')
    if (rawPhotoPath.split('/').any { it == ".." }) return null
    val normalizedPhoto = normalizeArchivePath(rawPhotoPath)
    if (normalizedPhoto.isEmpty()) return null
    if (normalizedPhoto in availableEntries) return normalizedPhoto

    val recipeSegments = normalizeArchivePath(recipeEntryName).split('/')
    val recipesFolderIndex = recipeSegments.dropLast(1).indexOfLast { it.equals("recipes", ignoreCase = true) }
    if (recipesFolderIndex > 0) {
        val prefix = recipeSegments.take(recipesFolderIndex).joinToString("/")
        val prefixedPhoto = "$prefix/$normalizedPhoto"
        if (prefixedPhoto in availableEntries) return prefixedPhoto
    }
    val recipeDir = recipeSegments.dropLast(1).joinToString("/")
    if (recipeDir.isNotEmpty()) {
        val siblingPhoto = "$recipeDir/$normalizedPhoto"
        if (siblingPhoto in availableEntries) return siblingPhoto
    }
    return null
}

