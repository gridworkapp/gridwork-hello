// The build tools and their versions. They match the Desk Dashboard app, so that the Compose code
// in your plugin lines up with what the app runs. Don't change them on their own.
plugins {
    base // gives "./gradlew clean", which removes the build folder with your plugin.zip
    id("com.android.library") version "8.9.2" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
}
