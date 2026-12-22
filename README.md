# Collect Recipe 

A native Android recipe organizer built with Kotlin and Jetpack Compose.

## Features

- Browse recipes by color-coded categories, with Default, Chicken, Fish, Noodles, and Chinese included.
- Create new categories and choose a color and emoji for each.
- Add, edit, search, and browse recipes.
- Select multiple recipes in a category to move them together or delete them with confirmation.
- Organize ingredients into named sections and check ingredients off while cooking.
- Record cooking time, servings, step-by-step directions, and optional notes.
- Add a photo to a recipe and show it at the top of its detail page; category recipe lists use a two-column square photo/name grid.
- Export selected recipes or the full collection as a ZIP archive with recipe text files and available photos.
- Import all recipes and available photos from a ZIP archive (or import a single recipe from a text file).
- On tablets, recipe details show ingredients and directions in separate scrolling panes, with wider category and recipe grids.

## Build

Open the project in Android Studio with Android SDK 35 installed, then sync Gradle and run the `app` configuration on an Android device or emulator (min SDK 26). Text recognition uses the bundled ML Kit Latin text recognizer and works on-device.

Recipe data is stored in the app's private SharedPreferences as JSON. Android retains this data across normal app updates. Uninstalling the app or clearing its storage removes local data; use recipe text exports as portable backups.
