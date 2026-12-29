package one.yufz.hmspush.app.widget

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.style.TextDecoration
import de.charlex.compose.HtmlText
import one.yufz.hmspush.R

@Composable
fun TipsDialog(zygiskEnabled: Boolean, onDismissRequest: () -> Unit) {
    AlertDialog(
        shape = ExpressiveDialogShape,
        onDismissRequest = onDismissRequest,
        title = {
            Text(if (zygiskEnabled) stringResource(R.string.hmspush_zygisk_installed) else stringResource(R.string.hmspush_zygisk_not_install))
        },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                HtmlText(
                    text = stringResource(id = R.string.hms_push_zygisk_tips),
                    color = LocalContentColor.current,
                    urlSpanStyle = SpanStyle(
                        color = MaterialTheme.colorScheme.primary,
                        textDecoration = TextDecoration.Underline
                    ),
                )
            }
        },
        confirmButton = {
            ExpressiveTextButton(onClick = onDismissRequest) {
                Text(text = stringResource(id = R.string.dialog_confirm))
            }
        }
    )
}
