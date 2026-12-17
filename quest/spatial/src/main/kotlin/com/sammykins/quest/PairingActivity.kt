package com.sammykins.quest

import android.os.Bundle
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meta.spatial.compose.ComposeFeature
import com.meta.spatial.compose.ComposeViewPanelRegistration
import com.meta.spatial.core.Entity
import com.meta.spatial.core.Pose
import com.meta.spatial.core.Quaternion
import com.meta.spatial.core.Query
import com.meta.spatial.core.SpatialFeature
import com.meta.spatial.core.Vector3
import com.meta.spatial.runtime.ReferenceSpace
import com.meta.spatial.toolkit.AppSystemActivity
import com.meta.spatial.toolkit.AvatarAttachment
import com.meta.spatial.toolkit.DpPerMeterDisplayOptions
import com.meta.spatial.toolkit.Grabbable
import com.meta.spatial.toolkit.Panel
import com.meta.spatial.toolkit.PanelRegistration
import com.meta.spatial.toolkit.QuadShapeOptions
import com.meta.spatial.toolkit.Transform
import com.meta.spatial.toolkit.UIPanelSettings
import com.meta.spatial.vr.LocomotionSystem
import com.meta.spatial.vr.VRFeature
import metavrx.uiset.compose.button.Button
import metavrx.uiset.compose.theme.UiSetTheme

class PairingActivity : AppSystemActivity() {
    private val app get() = application as QuestApplication
    private var waitingForHead = false

    override fun registerFeatures(): List<SpatialFeature> = listOf(VRFeature(this), ComposeFeature())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        systemManager.unregisterSystem<LocomotionSystem>()
    }

    override fun registerPanels(): List<PanelRegistration> =
        listOf(
            ComposeViewPanelRegistration(
                R.id.plex_pairing,
                { _, context ->
                    ComposeView(context).apply {
                        setContent { app.linkCode?.let { PairingCode(it) { openPanel(LibraryActivity::class.java) } } }
                    }
                },
                {
                    UIPanelSettings(
                        shape = QuadShapeOptions(width = 0.5f, height = 0.36f),
                        display = DpPerMeterDisplayOptions(dpPerMeter = 800f),
                    )
                },
            ),
        )

    override fun onSceneReady() {
        super.onSceneReady()
        scene.setReferenceSpace(ReferenceSpace.LOCAL_FLOOR)
        scene.enablePassthrough(true)
        waitingForHead = true
    }

    override fun onSceneTick() {
        super.onSceneTick()
        if (isFinishing) return
        if (app.linkCode == null) return openPanel(LibraryActivity::class.java)
        if (!waitingForHead) return
        val head =
            Query
                .where { has(AvatarAttachment.id) }
                .eval()
                .firstOrNull { it.isLocal() && it.getComponent<AvatarAttachment>().type == "head" }
                ?.tryGetComponent<Transform>()
                ?.transform ?: return
        if (head.t.y <= 0f) return
        val offset = head.q * Vector3(-0.82f, 0f, 1.35f)
        val pose = Pose(head.t + offset, Quaternion.lookRotation(offset))
        Entity.create(listOf(Panel(R.id.plex_pairing), Transform(pose), Grabbable()))
        waitingForHead = false
    }
}

@Composable
private fun PairingCode(
    code: String,
    back: () -> Unit,
) {
    UiSetTheme {
        Column(
            Modifier.fillMaxSize().background(Color(0xff181b21)),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
        ) {
            BasicText("plex.tv/link", style = TextStyle(Color.White, 24.sp))
            BasicText(code, style = TextStyle(Color.White, 54.sp, letterSpacing = 8.sp))
            Button(onClick = back) { BasicText("Back to window", style = TextStyle(Color.Black, 18.sp)) }
        }
    }
}

@Preview(widthDp = 400, heightDp = 288)
@Composable
private fun PairingPreview() = PairingCode("K7MW") {}
