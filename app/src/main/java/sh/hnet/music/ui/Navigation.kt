package sh.hnet.music.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable
import sh.hnet.music.R

/** Navigation bar destinations; each keeps its own back stack. The app's icons are filled (the owner, 1 Dec 2026; decisions-m3 item 8), an unselected destination keeps the outlined one as M3's bar draws it. */
enum class Tab(val root: Screen, @param:StringRes val label: Int, @param:DrawableRes val icon: Int, @param:DrawableRes val selectedIcon: Int) {
    LIBRARY(Screen.Library, R.string.label_nav_library, R.drawable.ic_library_music_outlined, R.drawable.ic_library_music),
    SEARCH(Screen.Search, R.string.label_nav_search, R.drawable.ic_search_outlined, R.drawable.ic_search),
    SETTINGS(Screen.Settings, R.string.label_nav_settings, R.drawable.ic_settings_outlined, R.drawable.ic_settings),
}

@Serializable
sealed interface Screen : NavKey {
    @Serializable data object Library : Screen
    @Serializable data class Album(val key: String) : Screen
    @Serializable data class Artist(val name: String) : Screen
    @Serializable data class ArtistTracks(val name: String) : Screen
    /** A genre's page; the key of "No genre" is empty (Genres.NONE). */
    @Serializable data class Genre(val key: String) : Screen
    @Serializable data class GenreTracks(val key: String) : Screen
    @Serializable data class GenreAlbums(val key: String) : Screen
    @Serializable data class Playlist(val id: Long) : Screen
    @Serializable data object Search : Screen
    @Serializable data object Settings : Screen
    @Serializable data object SettingsLibrary : Screen
    @Serializable data class SettingsFolder(val treeUri: String) : Screen
    @Serializable data object SettingsAbout : Screen
    @Serializable data object SettingsPlayback : Screen
    @Serializable data object SettingsLicenses : Screen
    @Serializable data object SettingsLanguage : Screen
    @Serializable data object SettingsReset : Screen
    @Serializable data object SettingsWhatsNew : Screen
    @Serializable data object SettingsLicense : Screen
    @Serializable data object SettingsLibraryViews : Screen
    @Serializable data object SettingsBackup : Screen
    @Serializable data object SettingsEqualizer : Screen
    /** The equalizer opened from a device's page: for that device alone. */
    @Serializable data object SettingsDeviceEqualizer : Screen
    @Serializable data object SettingsOutput : Screen
    @Serializable data class SettingsDevice(val key: String) : Screen
}
