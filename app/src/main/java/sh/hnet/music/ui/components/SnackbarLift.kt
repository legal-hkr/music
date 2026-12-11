package sh.hnet.music.ui.components

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.dp

/** The height a showing snackbar takes; a page's main action rises by it (as Clock's and Dialer's). */
val LocalSnackbarLift = compositionLocalOf { 0.dp }
