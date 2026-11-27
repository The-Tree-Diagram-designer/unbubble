package com.cognitivefirewall.testbed

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cognitivefirewall.testbed.C8Content.Role

/**
 * C8 (debug-only testbed): the same article as C8ListArticleActivity in a Compose LazyColumn (one contentType per row
 * shape; the title, subheadings and section headers carry the heading semantics; comment and related rows are clickable).
 * Ground truth from the LazyColumn's own layout info ([C8Truth]).
 */
class C8ComposeArticleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val rows = C8Content.article()
        val lastBody = C8Content.lastBodyIndex(rows)
        setContent {
            val state = rememberLazyListState()
            LaunchedEffect(state) {
                snapshotFlow { state.layoutInfo }.collect { info ->
                    val items = info.visibleItemsInfo
                    val first = items.firstOrNull()?.index ?: 0
                    val item = items.firstOrNull { it.index == lastBody }
                    C8Truth.bodyEnded = first > lastBody || (item != null && item.offset + item.size <= info.viewportEndOffset)
                }
            }
            LazyColumn(state = state, modifier = Modifier.fillMaxSize().background(Color.White).systemBarsPadding()) {
                itemsIndexed(rows, contentType = { _, r -> C8Views.typeOf(r.role) }) { _, r -> ArticleRow(r) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        C8Truth.enter("compose", true, C8Content.article().size)
        C8Truth.loadedRows = C8Truth.totalRows
    }
}

private val ink = Color(0xFF16181C)
private val muted = Color(0xFF555B66)

@Composable
private fun ArticleRow(r: C8Content.Row) {
    when (r.role) {
        Role.TITLE -> BasicText(r.text, Modifier.padding(16.dp, 16.dp, 16.dp, 8.dp).semantics { heading() }, TextStyle(color = ink, fontSize = 24.sp, fontWeight = FontWeight.Bold))
        Role.BODY, Role.BODY_LAST -> BasicText(r.text, Modifier.padding(16.dp, 8.dp), TextStyle(color = ink, fontSize = 18.sp, lineHeight = 26.sp))
        Role.SUBHEAD -> BasicText(r.text, Modifier.padding(16.dp, 16.dp, 16.dp, 4.dp).semantics { heading() }, TextStyle(color = ink, fontSize = 20.sp, fontWeight = FontWeight.Bold))
        Role.FIGURE -> Column(Modifier.padding(16.dp, 8.dp)) {
            Box(Modifier.fillMaxWidth().height(180.dp).background(Color(0xFFC9D3DD), RoundedCornerShape(6.dp)))
            BasicText(r.text, style = TextStyle(color = muted, fontSize = 13.sp))
        }
        Role.HDR_COMMENTS, Role.HDR_RELATED -> BasicText(
            r.text,
            Modifier.fillMaxWidth().background(Color(0xFFF1F2F5)).padding(16.dp, 16.dp, 16.dp, 8.dp).semantics { heading() },
            TextStyle(color = ink, fontSize = 18.sp, fontWeight = FontWeight.Bold),
        )
        Role.COMMENT -> Row(Modifier.fillMaxWidth().clickable { }.padding(16.dp, 8.dp)) {
            Box(Modifier.size(40.dp).background(Color(0xFFB8C4D6), RoundedCornerShape(6.dp)))
            Column(Modifier.padding(start = 12.dp)) {
                BasicText(r.text, style = TextStyle(color = Color(0xFF333A45), fontSize = 14.sp, fontWeight = FontWeight.Bold))
                BasicText(r.secondary.orEmpty(), style = TextStyle(color = ink, fontSize = 16.sp))
            }
        }
        Role.RELATED -> Row(Modifier.fillMaxWidth().clickable { }.padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(64.dp).background(Color(0xFFD9C9B8), RoundedCornerShape(6.dp)))
            BasicText(r.text, Modifier.padding(start = 12.dp), TextStyle(color = ink, fontSize = 16.sp))
        }
        else -> BasicText(r.text, Modifier.padding(16.dp), TextStyle(color = ink, fontSize = 17.sp))
    }
}
