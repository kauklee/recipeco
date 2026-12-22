package com.recipecollector

import android.content.Intent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.core.content.FileProvider
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import io.noties.markwon.Markwon
import android.widget.TextView

private val Cream = Color(0xFFF8F6F0)
private val Ink = Color(0xFF26362F)
private val Green = Color(0xFF426B54)
private val SectionRed = Color(0xFFB3261E)
private val Muted = Color(0xFF778079)
private val Line = Color(0xFFE9E5DB)

private fun persistPhoto(context: Context, source: Uri): Uri? = runCatching {
    val directory = File(context.filesDir, "recipe_photos").apply { mkdirs() }
    val destination = File(directory, "recipe_${System.currentTimeMillis()}_${java.util.UUID.randomUUID()}.jpg")
    context.contentResolver.openInputStream(source)?.use { input -> destination.outputStream().use { output -> input.copyTo(output) } }
        ?: error("Unable to read the selected photo")
    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", destination)
}.getOrNull()

private fun persistPhoto(context: Context, bitmap: Bitmap): Uri? = runCatching {
    val directory = File(context.filesDir, "recipe_photos").apply { mkdirs() }
    val destination = File(directory, "recipe_${System.currentTimeMillis()}_${java.util.UUID.randomUUID()}.jpg")
    FileOutputStream(destination).use { output -> bitmap.compress(Bitmap.CompressFormat.JPEG, 92, output) }
    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", destination)
}.getOrNull()

private fun writeRecipeArchive(context: Context, output: OutputStream, recipes: List<Recipe>, categories: List<FoodCategory>) {
    ZipOutputStream(output.buffered()).use { archive ->
        archive.putNextEntry(ZipEntry("README.txt"))
        archive.write("Recipe Collector export\nEach file in recipes/ contains one recipe and its metadata. Photo files, when present, are in photos/ and are referenced by photoFile in the recipe text file.\n".toByteArray(Charsets.UTF_8))
        archive.closeEntry()

        recipes.forEach { recipe ->
            val safeTitle = recipe.title.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifBlank { "Recipe" }
            val imagePath = if (recipe.photoUri.isNotBlank()) "photos/${recipe.id}.image" else ""
            val imageInput = recipe.photoUri.takeIf { it.isNotBlank() }?.let { value ->
                runCatching { context.contentResolver.openInputStream(Uri.parse(value)) }.getOrNull()
            }
            val usableImagePath = if (imageInput != null) imagePath else ""
            val text = exportRecipeText(
                recipe = recipe,
                category = categories.firstOrNull { it.name == recipe.category },
                clearPhotoUri = true,
                photoFile = usableImagePath
            )
            archive.putNextEntry(ZipEntry("recipes/${safeTitle}_${recipe.id}.recipe.txt"))
            archive.write(text.toByteArray(Charsets.UTF_8))
            archive.closeEntry()
            if (imageInput != null) {
                imageInput.use { input ->
                    archive.putNextEntry(ZipEntry(usableImagePath))
                    input.copyTo(archive)
                    archive.closeEntry()
                }
            }
        }
    }
}

private const val MAX_RECIPE_TEXT_BYTES = 5 * 1024 * 1024

private data class ImportedRecipeEntry(val export: RecipeTextExport, val photoUri: String)
private data class ZipImportResult(val recipes: List<ImportedRecipeEntry>, val skippedCount: Int)

private fun persistPhoto(context: Context, input: InputStream): Uri? = runCatching {
    val directory = File(context.filesDir, "recipe_photos").apply { mkdirs() }
    val destination = File(directory, "recipe_${System.currentTimeMillis()}_${java.util.UUID.randomUUID()}.jpg")
    destination.outputStream().use { output -> input.copyTo(output) }
    if (destination.length() == 0L) {
        destination.delete()
        return null
    }
    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", destination)
}.getOrNull()

private fun readBoundedUtf8(input: InputStream, maxBytes: Int = MAX_RECIPE_TEXT_BYTES): String {
    val buffer = ByteArray(8192)
    val output = ByteArrayOutputStream()
    var total = 0
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) error("Recipe text file exceeds maximum supported size")
        output.write(buffer, 0, read)
    }
    return output.toString(Charsets.UTF_8.name())
}

private fun readRecipeArchive(context: Context, sourceUri: Uri): ZipImportResult {
    val tempZip = File.createTempFile("recipe_import_", ".zip", context.cacheDir)
    return try {
        context.contentResolver.openInputStream(sourceUri)?.use { input ->
            FileOutputStream(tempZip).use { output -> input.copyTo(output) }
        } ?: error("Unable to open the selected ZIP file")

        ZipFile(tempZip).use { zip ->
            val entriesByPath = linkedMapOf<String, ZipEntry>()
            val enumeration = zip.entries()
            while (enumeration.hasMoreElements()) {
                val entry = enumeration.nextElement()
                if (!entry.isDirectory) {
                    val normalized = normalizeArchivePath(entry.name)
                    if (normalized.isNotEmpty() && !normalized.startsWith("__MACOSX/")) {
                        entriesByPath.putIfAbsent(normalized, entry)
                    }
                }
            }

            val recipeEntries = entriesByPath.filterKeys(::isRecipeArchiveEntry)
            if (recipeEntries.isEmpty()) error("No recipe files found in the selected ZIP file")

            val imported = mutableListOf<ImportedRecipeEntry>()
            val persistedPhotos = mutableMapOf<String, String>()
            var skipped = 0

            recipeEntries.forEach { (entryPath, entry) ->
                val parsed = runCatching {
                    val text = zip.getInputStream(entry).use { readBoundedUtf8(it) }
                    importRecipeText(text)
                }.getOrNull()

                if (parsed == null) {
                    skipped++
                } else {
                    val photoEntryPath = resolveArchivePhotoPath(entryPath, parsed.photoFile, entriesByPath.keys)
                    val resolvedPhotoUri = when {
                        photoEntryPath != null -> persistedPhotos.getOrPut(photoEntryPath) {
                            val photoEntry = entriesByPath.getValue(photoEntryPath)
                            zip.getInputStream(photoEntry).use { persistPhoto(context, it)?.toString().orEmpty() }
                        }
                        parsed.photoFile.isNotBlank() -> ""
                        else -> parsed.recipe.photoUri
                    }
                    imported += ImportedRecipeEntry(parsed, resolvedPhotoUri)
                }
            }

            if (imported.isEmpty()) error("No valid recipes found in the selected ZIP file")
            ZipImportResult(imported, skipped)
        }
    } finally {
        tempZip.delete()
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); setContent { RecipeCollectorApp() } }
}

@Composable
private fun RecipeCollectorApp() {
    val appContext = androidx.compose.ui.platform.LocalContext.current
    val preferences = remember { appContext.getSharedPreferences("recipe_collector", android.content.Context.MODE_PRIVATE) }
    var categories by remember { mutableStateOf(loadCategories(preferences)) }
    var recipes by remember { mutableStateOf(loadRecipes(preferences)) }
    var selectedCategory by remember { mutableStateOf(preferences.getString("selectedCategory", null)) }
    var selectedRecipe by remember { mutableStateOf(recipes.firstOrNull { it.title == preferences.getString("selectedRecipe", null) }) }
    var editing by remember { mutableStateOf(preferences.getBoolean("editing", false)) }
    var creatingCategory by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf(preferences.getString("query", "").orEmpty()) }
    var toast by remember { mutableStateOf<String?>(null) }
    var editingPhoto by remember { mutableStateOf<String?>(null) }
    var pendingExportRecipe by remember { mutableStateOf<Recipe?>(null) }
    var pendingZipRecipes by remember { mutableStateOf<List<Recipe>>(emptyList()) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(toast) { toast?.let { snackbar.showSnackbar(it); toast = null } }
    LaunchedEffect(categories) { saveCategories(preferences, categories) }
    LaunchedEffect(recipes) { saveRecipes(preferences, recipes) }
    LaunchedEffect(selectedCategory) { preferences.edit().putString("selectedCategory", selectedCategory).apply() }
    LaunchedEffect(selectedRecipe?.title) { preferences.edit().putString("selectedRecipe", selectedRecipe?.title).apply() }
    LaunchedEffect(editing) { preferences.edit().putBoolean("editing", editing).apply() }
    LaunchedEffect(query) { preferences.edit().putString("query", query).apply() }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri: Uri? ->
        if (uri != null) runCatching {
            val recipe = pendingExportRecipe ?: error("No recipe selected")
            val category = categories.firstOrNull { it.name == recipe.category }
            appContext.contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { it.write(exportRecipeText(recipe, category)) }
                ?: error("Unable to create the export file")
        }.onSuccess { toast = "Recipe exported" }.onFailure { toast = "Could not export recipe: ${it.localizedMessage.orEmpty()}" }
    }
    val zipExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri: Uri? ->
        if (uri != null) runCatching {
            val output = appContext.contentResolver.openOutputStream(uri) ?: error("Unable to create the ZIP file")
            writeRecipeArchive(appContext, output, pendingZipRecipes, categories)
        }.onSuccess { toast = "${pendingZipRecipes.size} recipes exported" }
            .onFailure { toast = "Could not export recipes: ${it.localizedMessage.orEmpty()}" }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) runCatching {
            val content = appContext.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: error("Unable to open the selected file")
            importRecipeText(content)
        }.onSuccess { imported ->
            val existingCategory = categories.firstOrNull { it.name.equals(imported.category.name, ignoreCase = true) }
            val category = existingCategory ?: imported.category
            if (existingCategory == null) categories = categories + category
            val importedRecipe = imported.recipe.copy(category = category.name)
            recipes = recipes.filterNot { it.title.equals(importedRecipe.title, true) && it.category.equals(importedRecipe.category, true) } + importedRecipe
            selectedRecipe = importedRecipe; selectedCategory = category.name; editing = false; toast = "Recipe imported"
        }.onFailure { toast = "Could not import recipe: ${it.localizedMessage.orEmpty()}" }
    }
    val scope = rememberCoroutineScope()
    var importingZip by remember { mutableStateOf(false) }
    val zipImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null && !importingZip) {
            importingZip = true
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { readRecipeArchive(appContext, uri) }
                }
                importingZip = false
                result.onSuccess { archive ->
                    var updatedCategories = categories
                    var updatedRecipes = recipes
                    archive.recipes.forEach { entry ->
                        val existingCategory = updatedCategories.firstOrNull {
                            it.name.equals(entry.export.category.name, ignoreCase = true)
                        }
                        val category = existingCategory ?: entry.export.category
                        if (existingCategory == null) updatedCategories = updatedCategories + category
                        val importedRecipe = entry.export.recipe.copy(
                            category = category.name,
                            photoUri = entry.photoUri
                        )
                        updatedRecipes = updatedRecipes.filterNot {
                            it.title.equals(importedRecipe.title, true) &&
                                it.category.equals(importedRecipe.category, true)
                        } + importedRecipe
                    }
                    categories = updatedCategories
                    recipes = updatedRecipes
                    val count = archive.recipes.size
                    val baseMessage = if (count == 1) "1 recipe imported" else "$count recipes imported"
                    toast = if (archive.skippedCount > 0) {
                        "$baseMessage (${archive.skippedCount} skipped)"
                    } else {
                        baseMessage
                    }
                }.onFailure {
                    toast = "Could not import recipes: ${it.localizedMessage.orEmpty()}"
                }
            }
        }
    }
    var ocrCallback by remember { mutableStateOf<((String) -> Unit)?>(null) }
    var showScanSource by remember { mutableStateOf(false) }
    var scanDialogIsForPhoto by remember { mutableStateOf(false) }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            editingPhoto = persistPhoto(appContext, uris.first())?.toString() ?: uris.first().toString()
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            val tasks = uris.mapNotNull { uri ->
                runCatching { recognizer.process(InputImage.fromFilePath(appContext, uri)) }.getOrNull()
            }
            if (tasks.isEmpty()) {
                toast = "Could not open the selected photos"
                recognizer.close()
            } else {
                com.google.android.gms.tasks.Tasks.whenAllSuccess<com.google.mlkit.vision.text.Text>(tasks)
                    .addOnSuccessListener { results ->
                        val recognized = results.map { it.text.trim() }.filter { it.isNotBlank() }
                        ocrCallback?.invoke(recognized.joinToString("\n\n"))
                        toast = when {
                            recognized.isEmpty() -> "No text found. Try clearer photos."
                            uris.size == 1 -> "Text added from photo"
                            else -> "Text scanned from ${uris.size} photos"
                        }
                        recognizer.close()
                    }
                    .addOnFailureListener { toast = "Could not read the selected photos"; recognizer.close() }
            }
        }
    }
    val recipePhotoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            editingPhoto = persistPhoto(appContext, uri)?.toString() ?: uri.toString()
            toast = "Recipe photo added"
        }
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap != null) {
            editingPhoto = persistPhoto(appContext, bitmap)?.toString()
            val textCallback = ocrCallback
            if (textCallback == null) {
                toast = if (editingPhoto != null) "Recipe photo added" else "Could not save recipe photo"
            } else {
                val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                recognizer.process(InputImage.fromBitmap(bitmap, 0)).addOnSuccessListener { text ->
                    textCallback.invoke(text.text); toast = if (text.text.isBlank()) "Photo added. No text found to read." else "Text read from photo"; recognizer.close()
                }.addOnFailureListener { toast = "Photo added, but text could not be read"; recognizer.close() }
            }
        }
    }
    fun requestScan(onText: (String) -> Unit) { ocrCallback = onText; scanDialogIsForPhoto = false; showScanSource = true }
    fun requestPhoto() { ocrCallback = null; scanDialogIsForPhoto = true; showScanSource = true }
    fun takePhoto() { showScanSource = false; camera.launch(null) }

    MaterialTheme(colorScheme = lightColorScheme(primary = Green, onPrimary = Color.White, background = Cream, surface = Cream, onSurface = Ink)) {
        Scaffold(containerColor = Cream, snackbarHost = { SnackbarHost(snackbar) }) { pad ->
            Column(Modifier.fillMaxSize().padding(pad)) {
                when {
                    editing -> RecipeEditor(selectedRecipe, categories.map { it.name }, onBack = { editing = false }, onScan = ::requestScan, onAddPhoto = ::requestPhoto, onSave = { recipe ->
                        val saved = recipe.copy(id = selectedRecipe?.id ?: recipe.id, photoUri = editingPhoto ?: selectedRecipe?.photoUri.orEmpty())
                        recipes = if (selectedRecipe == null) recipes + saved else recipes.map {
                            if (it.id == selectedRecipe?.id) saved else it
                        }
                        selectedRecipe = saved; editingPhoto = null; selectedCategory = saved.category; editing = false; toast = "Recipe saved"
                    })
                    selectedRecipe != null -> RecipeDetail(selectedRecipe!!, categories, onBack = { selectedRecipe = null }, onEdit = { editingPhoto = selectedRecipe?.photoUri; editing = true }, onCategoryChange = { newCategory ->
                        val oldRecipe = selectedRecipe!!
                        val moved = oldRecipe.copy(category = newCategory)
                        recipes = recipes.map { if (it.id == oldRecipe.id) moved else it }
                        selectedRecipe = moved; selectedCategory = newCategory; toast = "Recipe moved to $newCategory"
                    }, onExport = { recipe -> pendingExportRecipe = recipe; exportLauncher.launch("${recipe.title.replace(Regex("[^A-Za-z0-9 _-]"), "").ifBlank { "Recipe" }}.recipe.txt") })
                    selectedCategory != null -> RecipeListScreen(
                        category = selectedCategory!!,
                        recipes = recipes.filter { it.category == selectedCategory && it.title.contains(query, true) },
                        categories = categories,
                        query = query,
                        onQuery = { query = it },
                        onRecipe = { selectedRecipe = it },
                        onAdd = { selectedRecipe = null; editingPhoto = null; editing = true },
                        onBack = { selectedCategory = null },
                        onDeleteRecipes = { selected -> recipes = recipes.filterNot { it.id in selected }; toast = "${selected.size} recipes deleted" },
                        onMoveRecipes = { selected, target -> recipes = recipes.map { if (it.id in selected) it.copy(category = target) else it }; toast = "${selected.size} recipes moved to $target" },
                        onExportRecipes = { selected ->
                            val chosenRecipes = recipes.filter { it.id in selected }
                            pendingZipRecipes = chosenRecipes
                            if (chosenRecipes.isNotEmpty()) zipExportLauncher.launch("selected_recipes.zip")
                        }
                    )
                    else -> HomeScreen(
                        categories = categories,
                        recipes = recipes,
                        query = query,
                        onQuery = { query = it },
                        onCategory = { selectedCategory = it },
                        onAddCategory = { creatingCategory = true },
                        onRecipe = { selectedRecipe = it },
                        onAddRecipe = { selectedRecipe = null; editingPhoto = null; editing = true },
                        onImportRecipe = { importLauncher.launch(arrayOf("text/plain", "text/*")) },
                        onImportZip = { zipImportLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
                        onExportAll = {
                            if (recipes.isEmpty()) toast = "There are no recipes to export"
                            else { pendingZipRecipes = recipes; zipExportLauncher.launch("all_recipes.zip") }
                        }
                    )
                }
            }
        }
    }
    if (showScanSource) {
        AlertDialog(
            onDismissRequest = { showScanSource = false },
            title = { Text(if (scanDialogIsForPhoto) "Add recipe photo" else "Scan recipe text", color = Ink, fontWeight = FontWeight.Bold) },
            text = { Text(if (scanDialogIsForPhoto) "Take a photo or choose an existing image for this recipe." else "Take a new photo, or select several recipe photos and screenshots from your library.", color = Muted) },
            confirmButton = {
                TextButton(onClick = {
                    showScanSource = false
                    if (scanDialogIsForPhoto) recipePhotoPicker.launch("image/*") else photoPicker.launch("image/*")
                }) {
                    Icon(Icons.Default.Image, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(if (scanDialogIsForPhoto) "Choose photo" else "Choose photos")
                }
            },
            dismissButton = {
                TextButton(onClick = ::takePhoto) {
                    Icon(Icons.Default.CameraAlt, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Take photo")
                }
            },
            containerColor = Cream
        )
    }
    if (importingZip) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Importing recipes", color = Ink, fontWeight = FontWeight.Bold) },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    CircularProgressIndicator(color = Green, modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
                    Text("Reading recipes and photos from the ZIP file…", color = Muted, fontSize = 14.sp)
                }
            },
            confirmButton = {},
            containerColor = Cream
        )
    }
    if (creatingCategory) CategoryDialog(onDismiss = { creatingCategory = false }, onCreate = { name, color, emoji -> categories = categories + FoodCategory(name, color, emoji); creatingCategory = false })
}

@Composable
private fun BrandHeader(title: String, subtitle: String, back: (() -> Unit)? = null, action: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        if (back != null) { IconButton(onClick = back, modifier = Modifier.size(42.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Ink) }; Spacer(Modifier.width(8.dp)) }
        Column(Modifier.weight(1f)) { Text(title, fontSize = 25.sp, fontWeight = FontWeight.Bold, color = Ink); if (subtitle.isNotBlank()) Text(subtitle, fontSize = 13.sp, color = Muted) }
        if (action != null) action()
    }
}

@Composable
private fun SearchBar(value: String, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth().padding(horizontal = 22.dp), placeholder = { Text("Search your recipes", color = Muted) }, leadingIcon = { Icon(Icons.Default.Search, null, tint = Muted) }, singleLine = true, shape = RoundedCornerShape(16.dp), colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = Line, focusedBorderColor = Green, unfocusedContainerColor = Color.White, focusedContainerColor = Color.White))
}

@Composable
private fun HomeScreen(
    categories: List<FoodCategory>,
    recipes: List<Recipe>,
    query: String,
    onQuery: (String) -> Unit,
    onCategory: (String) -> Unit,
    onAddCategory: () -> Unit,
    onRecipe: (Recipe) -> Unit,
    onAddRecipe: () -> Unit,
    onImportRecipe: () -> Unit,
    onImportZip: () -> Unit,
    onExportAll: () -> Unit
) {
    var showMenu by remember { mutableStateOf(false) }
    val screenWidth = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
    val categoryColumns = when { screenWidth >= 840 -> 5; screenWidth >= 600 -> 4; else -> 3 }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 28.dp)) {
        item {
            BrandHeader("Recipe Collector", "A little inspiration for your table", action = {
                Box {
                    IconButton(onClick = { showMenu = true }) { Icon(Icons.Default.Settings, "Settings", tint = Ink) }
                    DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                        DropdownMenuItem(text = { Text("Export all recipes") }, onClick = { showMenu = false; onExportAll() })
                        DropdownMenuItem(text = { Text("Import recipe from text file") }, onClick = { showMenu = false; onImportRecipe() })
                        DropdownMenuItem(text = { Text("Import recipes from ZIP file") }, onClick = { showMenu = false; onImportZip() })
                    }
                }
            })
            SearchBar(query, onQuery)
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onAddRecipe, modifier = Modifier.weight(1f).height(48.dp), shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = Green)) {
                    Icon(Icons.Default.Add, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(5.dp)); Text("Add Recipe", maxLines = 1)
                }
                OutlinedButton(onClick = onAddCategory, modifier = Modifier.weight(1f).height(48.dp), shape = RoundedCornerShape(14.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Green)) {
                    Icon(Icons.Default.Add, null, modifier = Modifier.size(18.dp), tint = Green); Spacer(Modifier.width(5.dp)); Text("Add Category", maxLines = 1, color = Green)
                }
            }
            Spacer(Modifier.height(18.dp))
        }
        items(categories.chunked(categoryColumns)) { row ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                row.forEach { category ->
                    val count = recipes.count { it.category == category.name }
                    Column(Modifier.weight(1f).height(112.dp).background(category.tint, RoundedCornerShape(18.dp)).clickable { onCategory(category.name) }.padding(11.dp), verticalArrangement = Arrangement.SpaceBetween) {
                        Text(category.emoji, fontSize = 24.sp)
                        Column {
                            Text(category.name, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("$count recipes", fontSize = 10.sp, color = Ink.copy(alpha = .67f), maxLines = 1)
                        }
                    }
                }
                repeat(categoryColumns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        item { Spacer(Modifier.height(25.dp)); Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp), verticalAlignment = Alignment.CenterVertically) { Text("Recently added", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = Ink, modifier = Modifier.weight(1f)); Text("See all", fontSize = 13.sp, color = Green) }; Spacer(Modifier.height(8.dp)) }
        items(recipes.filter { it.title.contains(query, true) }.take(4)) { recipe -> RecipeRow(recipe, onRecipe) }
    }
}

@Composable
private fun RecipeRow(recipe: Recipe, onClick: (Recipe) -> Unit, selectionMode: Boolean = false, selected: Boolean = false, onToggleSelection: () -> Unit = {}) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val thumbnail = remember(recipe.photoUri) {
        if (recipe.photoUri.isBlank()) null
        else runCatching { context.contentResolver.openInputStream(Uri.parse(recipe.photoUri))?.use { BitmapFactory.decodeStream(it) } }.getOrNull()
    }
    val rowAction = if (selectionMode) Modifier.toggleable(value = selected, role = Role.Checkbox) { onToggleSelection() } else Modifier.clickable { onClick(recipe) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 6.dp).background(Color.White, RoundedCornerShape(18.dp)).then(rowAction).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        if (selectionMode) Checkbox(checked = selected, onCheckedChange = null, modifier = Modifier.size(36.dp))
        if (thumbnail != null) androidx.compose.foundation.Image(thumbnail.asImageBitmap(), null, Modifier.size(60.dp).clip(RoundedCornerShape(14.dp)), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        Column(Modifier.weight(1f).padding(start = if (thumbnail != null || selectionMode) 8.dp else 0.dp)) { Text(recipe.title, fontWeight = FontWeight.SemiBold, color = Ink, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis); Spacer(Modifier.height(4.dp)); Text("${recipe.time}  ·  ${recipe.category}", color = Muted, fontSize = 12.sp) }
        Icon(Icons.Default.ChevronRight, null, tint = Muted)
    }
}

@Composable
private fun RecipeGridCard(recipe: Recipe, selectionMode: Boolean, selected: Boolean, onOpen: () -> Unit, onToggleSelection: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val photo = remember(recipe.photoUri) {
        if (recipe.photoUri.isBlank()) null
        else runCatching { context.contentResolver.openInputStream(Uri.parse(recipe.photoUri))?.use { BitmapFactory.decodeStream(it) } }.getOrNull()
    }
    Card(
        onClick = { if (selectionMode) onToggleSelection() else onOpen() },
        modifier = Modifier.fillMaxWidth().aspectRatio(0.95f),
        shape = RoundedCornerShape(20.dp),
        border = androidx.compose.foundation.BorderStroke(if (selected) 2.dp else 1.dp, if (selected) Green else Line),
        colors = CardDefaults.cardColors(containerColor = Color.White)
    ) {
        Box(Modifier.fillMaxSize()) {
            if (photo != null) {
                androidx.compose.foundation.Image(photo.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            } else {
                Box(Modifier.fillMaxSize().padding(18.dp), Alignment.Center) {
                    Text(recipe.title, color = Ink, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 5, overflow = TextOverflow.Ellipsis)
                }
            }
            if (selectionMode) {
                Box(Modifier.align(Alignment.TopEnd).padding(6.dp).background(Color.White.copy(alpha = .94f), CircleShape)) {
                    Checkbox(checked = selected, onCheckedChange = null)
                }
            }
        }
    }
}

@Composable
private fun RecipeListScreen(
    category: String,
    recipes: List<Recipe>,
    categories: List<FoodCategory>,
    query: String,
    onQuery: (String) -> Unit,
    onRecipe: (Recipe) -> Unit,
    onAdd: () -> Unit,
    onBack: () -> Unit,
    onDeleteRecipes: (Set<String>) -> Unit,
    onMoveRecipes: (Set<String>, String) -> Unit,
    onExportRecipes: (Set<String>) -> Unit
) {
    var selectionMode by remember(category) { mutableStateOf(false) }
    var selectedRecipeIds by remember(category) { mutableStateOf(setOf<String>()) }
    var showDeleteConfirmation by remember { mutableStateOf(false) }
    var showMoveMenu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        BrandHeader(category, "${recipes.size} recipes in your collection", onBack, action = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (recipes.isNotEmpty()) TextButton(onClick = {
                    selectionMode = !selectionMode
                    selectedRecipeIds = emptySet()
                }) { Text(if (selectionMode) "Cancel" else "Select", color = Green) }
                IconButton(onClick = onAdd) { Icon(Icons.Default.Add, "Add recipe", tint = Green) }
            }
        })
        SearchBar(query, onQuery)
        if (selectionMode) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${selectedRecipeIds.size} selected", Modifier.weight(1f), color = Muted, fontSize = 13.sp)
                    IconButton(enabled = selectedRecipeIds.isNotEmpty(), onClick = { showDeleteConfirmation = true }) {
                        Icon(Icons.Default.Delete, "Delete selected recipes", tint = if (selectedRecipeIds.isNotEmpty()) SectionRed else Muted)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    Box {
                        TextButton(enabled = selectedRecipeIds.isNotEmpty(), onClick = { showMoveMenu = true }) { Text("Move to category", color = Green) }
                        DropdownMenu(expanded = showMoveMenu, onDismissRequest = { showMoveMenu = false }) {
                            categories.filter { it.name != category }.forEach { target ->
                                DropdownMenuItem(text = { Text(target.name) }, onClick = {
                                    showMoveMenu = false
                                    onMoveRecipes(selectedRecipeIds, target.name)
                                    selectedRecipeIds = emptySet(); selectionMode = false
                                })
                            }
                        }
                    }
                    TextButton(enabled = selectedRecipeIds.isNotEmpty(), onClick = {
                        onExportRecipes(selectedRecipeIds)
                        selectedRecipeIds = emptySet(); selectionMode = false
                    }) { Text("Export ZIP", color = Green) }
                }
            }
        }
        if (recipes.isEmpty()) Box(Modifier.fillMaxSize(), Alignment.Center) { Column(horizontalAlignment = Alignment.CenterHorizontally) { Text("🍽️", fontSize = 48.sp); Spacer(Modifier.height(12.dp)); Text("No recipes here yet", fontSize = 17.sp, fontWeight = FontWeight.SemiBold); Text("Add your first one to get started", color = Muted); Spacer(Modifier.height(12.dp)); Button(onAdd, colors = ButtonDefaults.buttonColors(containerColor = Green)) { Text("Add recipe") } } }
        else LazyVerticalGrid(
            columns = GridCells.Fixed(when {
                androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 840 -> 4
                androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 600 -> 3
                else -> 2
            }),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 22.dp, top = 8.dp, end = 22.dp, bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            gridItems(recipes, key = { it.id }) { recipe ->
                RecipeGridCard(recipe, selectionMode, recipe.id in selectedRecipeIds, onOpen = { onRecipe(recipe) }) {
                    selectedRecipeIds = if (recipe.id in selectedRecipeIds) selectedRecipeIds - recipe.id else selectedRecipeIds + recipe.id
                }
            }
        }
    }
    if (showDeleteConfirmation) AlertDialog(
        onDismissRequest = { showDeleteConfirmation = false },
        title = { Text("Delete ${selectedRecipeIds.size} recipes?") },
        text = { Text("The selected recipes will be permanently removed from this device.") },
        confirmButton = { TextButton(onClick = { showDeleteConfirmation = false; onDeleteRecipes(selectedRecipeIds); selectedRecipeIds = emptySet(); selectionMode = false }) { Text("Delete", color = SectionRed) } },
        dismissButton = { TextButton(onClick = { showDeleteConfirmation = false }) { Text("Cancel", color = Muted) } },
        containerColor = Cream
    )
}

@Composable
private fun RecipeDetail(recipe: Recipe, categories: List<FoodCategory>, onBack: () -> Unit, onEdit: () -> Unit, onCategoryChange: (String) -> Unit, onExport: (Recipe) -> Unit) {
    var checked by remember(recipe.id) { mutableStateOf(setOf<String>()) }
    val toggleIngredient: (String) -> Unit = { ingredient ->
        checked = if (ingredient in checked) checked - ingredient else checked + ingredient
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val tabletLayout = androidx.compose.ui.platform.LocalConfiguration.current.smallestScreenWidthDp >= 600 &&
            maxWidth >= 600.dp && maxHeight >= 480.dp
        if (tabletLayout) {
            Column(Modifier.fillMaxSize()) {
                RecipeDetailHeader(recipe, categories, onBack, onEdit, onCategoryChange, onExport, tablet = true)
                HorizontalDivider(color = Line, modifier = Modifier.padding(horizontal = 22.dp))
                Row(Modifier.fillMaxWidth().weight(1f)) {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        contentPadding = PaddingValues(bottom = 24.dp)
                    ) {
                        ingredientItems(recipe, checked, toggleIngredient, 16.sp)
                    }
                    Box(Modifier.fillMaxHeight().width(1.dp).background(Line))
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        contentPadding = PaddingValues(bottom = 24.dp)
                    ) {
                        directionItems(recipe, 16.sp)
                    }
                }
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 34.dp)) {
                item { RecipeDetailHeader(recipe, categories, onBack, onEdit, onCategoryChange, onExport) }
                item { HorizontalDivider(color = Line, modifier = Modifier.padding(horizontal = 22.dp, vertical = 10.dp)) }
                ingredientItems(recipe, checked, toggleIngredient)
                item { HorizontalDivider(color = Line, modifier = Modifier.padding(horizontal = 22.dp, vertical = 12.dp)) }
                directionItems(recipe)
            }
        }
    }
}

@Composable
private fun RecipeDetailHeader(
    recipe: Recipe,
    categories: List<FoodCategory>,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onCategoryChange: (String) -> Unit,
    onExport: (Recipe) -> Unit,
    tablet: Boolean = false
) {
    var categoryMenuOpen by remember(recipe.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        BrandHeader("Recipe", recipe.category, onBack, action = {
            Row {
                IconButton(onClick = { onExport(recipe) }) { Icon(Icons.Default.Share, "Export recipe", tint = Green) }
                Box {
                    IconButton(onClick = { categoryMenuOpen = true }) { Icon(Icons.Default.MoreHoriz, "Change category", tint = Green) }
                    DropdownMenu(expanded = categoryMenuOpen, onDismissRequest = { categoryMenuOpen = false }) {
                        categories.forEach { category ->
                            DropdownMenuItem(text = { Text(category.name) }, onClick = {
                                categoryMenuOpen = false
                                if (category.name != recipe.category) onCategoryChange(category.name)
                            })
                        }
                    }
                }
                IconButton(onClick = onEdit) { Icon(Icons.Default.Edit, "Edit recipe", tint = Green) }
            }
        })
        if (recipe.photoUri.isNotBlank()) {
            val context = androidx.compose.ui.platform.LocalContext.current
            val bitmap = remember(recipe.photoUri) {
                runCatching { context.contentResolver.openInputStream(Uri.parse(recipe.photoUri))?.use { BitmapFactory.decodeStream(it) } }.getOrNull()
            }
            if (bitmap != null) {
                androidx.compose.foundation.Image(
                    bitmap.asImageBitmap(), null,
                    Modifier.fillMaxWidth().padding(horizontal = 22.dp).height(if (tablet) 220.dp else 190.dp).clip(RoundedCornerShape(26.dp)),
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop
                )
            }
        }
        Spacer(Modifier.height(18.dp))
        Text(recipe.title, Modifier.padding(horizontal = 22.dp), fontSize = if (tablet) 30.sp else 26.sp, lineHeight = if (tablet) 36.sp else 31.sp, fontWeight = FontWeight.Bold, color = Ink)
        Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            InfoChip(Icons.Default.Timer, recipe.time)
            InfoChip(Icons.Default.MenuBook, recipe.servings.toString() + " servings")
        }
    }
}

private fun LazyListScope.ingredientItems(recipe: Recipe, checked: Set<String>, onToggle: (String) -> Unit, bodySize: TextUnit = 14.sp) {
    item {
        Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Ingredients", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Ink, modifier = Modifier.weight(1f))
            Text("Tap to check off", fontSize = 12.sp, color = Muted)
        }
    }
    items(recipe.sections) { section ->
        Column {
            Text(section.name, Modifier.padding(start = 22.dp, top = 14.dp, bottom = 4.dp), color = Green, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            section.lines.forEach { ingredient ->
                if (isRedSectionHeader(ingredient)) {
                    MarkdownText(ingredient, Modifier.padding(start = 22.dp, top = 10.dp, end = 22.dp, bottom = 3.dp), color = SectionRed, fontSize = 16.sp)
                } else {
                    val isChecked = ingredient in checked
                    Row(
                        Modifier.fillMaxWidth().clickable { onToggle(ingredient) }.padding(horizontal = 22.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(22.dp).border(1.5.dp, if (isChecked) Green else Line, RoundedCornerShape(7.dp))
                                .background(if (isChecked) Green else Color.Transparent, RoundedCornerShape(7.dp)),
                            Alignment.Center
                        ) {
                            if (isChecked) Icon(Icons.Default.Check, null, tint = Color.White, modifier = Modifier.size(15.dp))
                        }
                        MarkdownText(ingredient, Modifier.padding(start = 12.dp).weight(1f), color = if (isChecked) Muted else Ink, fontSize = bodySize)
                    }
                }
            }
        }
    }
}

private fun LazyListScope.directionItems(recipe: Recipe, bodySize: TextUnit = 14.sp) {
    item {
        Text("Directions", Modifier.padding(horizontal = 22.dp, vertical = 8.dp), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Ink)
    }
    items(recipe.steps.withIndex().toList()) { (index, step) ->
        if (isRedSectionHeader(step)) {
            MarkdownText(step, Modifier.padding(horizontal = 22.dp, vertical = 10.dp), color = SectionRed, fontSize = 16.sp)
        } else {
            val stepNumber = recipe.steps.take(index + 1).count { !isRedSectionHeader(it) }
            val stepMarkdown = step.replace(Regex("^\\s*\\d+[.)]\\s+"), "")
            Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 10.dp), verticalAlignment = Alignment.Top) {
                Box(Modifier.size(30.dp).background(Color(0xFFE4EBDD), CircleShape), Alignment.Center) {
                    Text(stepNumber.toString(), color = Green, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
                MarkdownText(stepMarkdown, Modifier.weight(1f).padding(start = 13.dp, top = 4.dp), color = Ink, fontSize = bodySize)
            }
        }
    }
    if (recipe.notes.isNotBlank()) item {
        Column(Modifier.padding(horizontal = 22.dp, vertical = 12.dp).fillMaxWidth().background(Color(0xFFF2EBD8), RoundedCornerShape(16.dp)).padding(16.dp)) {
            Text("A little note", color = Green, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(5.dp))
            MarkdownText(recipe.notes, color = Ink, fontSize = bodySize)
        }
    }
}

private fun isRedSectionHeader(markdown: String): Boolean {
    val line = markdown.trimStart()
    return line == "##" || line.startsWith("## ") || line.startsWith("##\t")
}

@Composable
private fun MarkdownText(markdown: String, modifier: Modifier = Modifier, color: Color = Ink, fontSize: TextUnit = 14.sp) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val renderer = remember(context) { Markwon.builder(context).build() }
    AndroidView(
        modifier = modifier.fillMaxWidth(),
        factory = { viewContext -> TextView(viewContext).apply { setTextColor(color.toArgb()); textSize = fontSize.value } },
        update = { textView ->
            textView.setTextColor(color.toArgb())
            textView.textSize = fontSize.value
            renderer.setMarkdown(textView, markdown)
        }
    )
}

@Composable
private fun InfoChip(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) { Row(Modifier.background(Color.White, RoundedCornerShape(30.dp)).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) { Icon(icon, null, modifier = Modifier.size(16.dp), tint = Green); Text(text, Modifier.padding(start = 6.dp), fontSize = 12.sp, color = Ink) } }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecipeEditor(recipe: Recipe?, categories: List<String>, onBack: () -> Unit, onScan: ((String) -> Unit) -> Unit, onAddPhoto: () -> Unit, onSave: (Recipe) -> Unit) {
    var title by remember { mutableStateOf(recipe?.title ?: "") }; var category by remember { mutableStateOf(recipe?.category ?: categories.firstOrNull().orEmpty()) }; var time by remember { mutableStateOf(recipe?.time ?: "30 min") }; var servings by remember { mutableStateOf((recipe?.servings ?: 2).toString()) }; var notes by remember { mutableStateOf(recipe?.notes ?: "") }
    var sections by remember { mutableStateOf(recipe?.sections ?: listOf(IngredientSection("Ingredients", emptyList()))) }; var stepsText by remember { mutableStateOf(recipe?.steps?.joinToString("\n") ?: "") }; var expandedCategory by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 30.dp)) {
        item { BrandHeader(if (recipe == null) "New recipe" else "Edit recipe", "Add the details you want to remember", onBack, action = { TextButton(onClick = { if (title.isNotBlank()) onSave(Recipe(title.trim(), category, time.trim(), servings.toIntOrNull() ?: 2, sections, stepsText.lines().map { it.trim() }.filter { it.isNotBlank() }, notes.trim())) }) { Text("Save", color = Green, fontWeight = FontWeight.Bold) } }) }
        item {
            Column(Modifier.padding(horizontal = 22.dp)) {
                Text("THE BASICS", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                Spacer(Modifier.height(8.dp)); EditorField("Recipe name", title, { title = it }, "e.g. Sunday roast chicken")
                ExposedDropdownMenuBox(expanded = expandedCategory, onExpandedChange = { expandedCategory = it }) { OutlinedTextField(category, {}, Modifier.fillMaxWidth().menuAnchor(), readOnly = true, label = { Text("Recipe category") }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expandedCategory) }, shape = RoundedCornerShape(14.dp), colors = fieldColors()); ExposedDropdownMenu(expandedCategory, { expandedCategory = false }) { categories.forEach { DropdownMenuItem(text = { Text(it) }, onClick = { category = it; expandedCategory = false }) } } }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Box(Modifier.weight(1f)) { EditorField("Cooking time", time, { time = it }, "30 min") }; Box(Modifier.weight(1f)) { EditorField("Servings", servings, { servings = it }, "2") } }
                Spacer(Modifier.height(14.dp)); EditorSectionTitle("INGREDIENTS", "Each part gets its own list")
            }
        }
        items(sections.withIndex().toList()) { (i, section) ->
            Column(Modifier.padding(horizontal = 22.dp, vertical = 5.dp).fillMaxWidth().background(Color.White, RoundedCornerShape(18.dp)).padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) { OutlinedTextField(section.name, { value -> sections = sections.mapIndexed { idx, old -> if (idx == i) old.copy(name = value) else old } }, Modifier.weight(1f), label = { Text("Section name") }, singleLine = true, shape = RoundedCornerShape(12.dp), colors = fieldColors()); IconButton(onClick = { if (sections.size > 1) sections = sections.filterIndexed { idx, _ -> idx != i } }) { Icon(Icons.Default.Close, "Remove section", tint = Muted) } }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(section.lines.joinToString("\n"), { value -> sections = sections.mapIndexed { idx, old -> if (idx == i) old.copy(lines = value.lines()) else old } }, Modifier.fillMaxWidth().heightIn(min = 95.dp), label = { Text("One ingredient per line") }, placeholder = { Text("2 cloves garlic\n1 tbsp olive oil") }, shape = RoundedCornerShape(12.dp), colors = fieldColors())
                TextButton(onClick = { onScan { text -> sections = sections.mapIndexed { idx, old -> if (idx == i) old.copy(lines = (old.lines.filter { it.isNotBlank() } + text.lines().map { it.trim() }.filter { it.isNotBlank() })) else old } } }) { Icon(Icons.Default.CameraAlt, null, modifier = Modifier.size(17.dp)); Text("Scan ingredients") }
            }
        }
        item { TextButton(onClick = { sections = sections + IngredientSection("New section", emptyList()) }, Modifier.padding(start = 16.dp)) { Icon(Icons.Default.Add, null); Text("Add ingredient section") } }
        item {
            Column(Modifier.padding(horizontal = 22.dp)) {
                Spacer(Modifier.height(12.dp)); EditorSectionTitle("DIRECTIONS", "One step per line")
                OutlinedTextField(stepsText, { stepsText = it }, Modifier.fillMaxWidth().heightIn(min = 145.dp), placeholder = { Text("1. Prepare the ingredients\n2. Cook until golden\n3. Serve and enjoy") }, shape = RoundedCornerShape(14.dp), colors = fieldColors())
                TextButton(onClick = { onScan { stepsText = listOf(stepsText, it).filter { part -> part.isNotBlank() }.joinToString("\n") } }) { Icon(Icons.Default.CameraAlt, null, modifier = Modifier.size(17.dp)); Text("Scan directions") }
                Spacer(Modifier.height(12.dp)); EditorSectionTitle("NOTES & PHOTOS", "Add personal touches")
                OutlinedTextField(notes, { notes = it }, Modifier.fillMaxWidth().heightIn(min = 88.dp), label = { Text("Notes (optional)") }, placeholder = { Text("Substitutions, memories, serving ideas…") }, shape = RoundedCornerShape(14.dp), colors = fieldColors())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = onAddPhoto, shape = RoundedCornerShape(12.dp)) { Icon(Icons.Default.Image, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(7.dp)); Text("Add recipe photo") }
                    TextButton(onClick = { onScan { scanned -> notes = listOf(notes, scanned).filter { it.isNotBlank() }.joinToString("\n") } }) { Icon(Icons.Default.CameraAlt, null, modifier = Modifier.size(17.dp)); Text("Scan notes") }
                }
                Spacer(Modifier.height(14.dp)); Button(onClick = { if (title.isNotBlank()) onSave(Recipe(title.trim(), category, time.trim(), servings.toIntOrNull() ?: 2, sections.map { it.copy(lines = it.lines.map(String::trim).filter(String::isNotBlank)) }, stepsText.lines().map(String::trim).filter(String::isNotBlank), notes.trim())) }, Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(16.dp), colors = ButtonDefaults.buttonColors(containerColor = Green)) { Text("Save recipe", fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}

@Composable
private fun EditorField(label: String, value: String, onChange: (String) -> Unit, placeholder: String) { OutlinedTextField(value, onChange, Modifier.fillMaxWidth().padding(vertical = 4.dp), label = { Text(label) }, placeholder = { Text(placeholder) }, singleLine = true, shape = RoundedCornerShape(14.dp), colors = fieldColors()) }
@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = Line, focusedBorderColor = Green, unfocusedContainerColor = Color.White, focusedContainerColor = Color.White)
@Composable
private fun EditorSectionTitle(title: String, subtitle: String) { Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text(title, color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp); Text(subtitle, color = Muted, fontSize = 12.sp) } } }

@Composable
private fun CategoryDialog(onDismiss: () -> Unit, onCreate: (String, Color, String) -> Unit) {
    var name by remember { mutableStateOf("") }; var selected by remember { mutableIntStateOf(0) }; var emoji by remember { mutableStateOf("✨") }
    val colors = listOf(Color(0xFFF1D9C2), Color(0xFFD6E9E5), Color(0xFFF3E5B9), Color(0xFFE7DCEB), Color(0xFFDDE6C9), Color(0xFFF2DADB))
    AlertDialog(onDismissRequest = onDismiss, title = { Text("New category", color = Ink, fontWeight = FontWeight.Bold) }, text = { Column { Text("Create a colorful home for your recipes.", color = Muted, fontSize = 13.sp); Spacer(Modifier.height(12.dp)); OutlinedTextField(name, { name = it }, label = { Text("Category name") }, singleLine = true); Spacer(Modifier.height(12.dp)); Text("Choose a color", color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold); Row(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) { colors.forEachIndexed { index, color -> Box(Modifier.size(34.dp).background(color, CircleShape).border(if (index == selected) 2.dp else 0.dp, Green, CircleShape).clickable { selected = index }, Alignment.Center) { if (index == selected) Icon(Icons.Default.Check, null, tint = Green, modifier = Modifier.size(18.dp)) } } }; OutlinedTextField(emoji, { emoji = it.take(2) }, label = { Text("Emoji (optional)") }, singleLine = true) } }, confirmButton = { TextButton(onClick = { if (name.isNotBlank()) onCreate(name.trim(), colors[selected], emoji.ifBlank { "✨" }) }) { Text("Create", color = Green, fontWeight = FontWeight.Bold) } }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = Muted) } }, containerColor = Cream)
}
