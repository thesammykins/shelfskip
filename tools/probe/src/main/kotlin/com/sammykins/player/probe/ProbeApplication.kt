package com.sammykins.player.probe

import android.app.Application
import android.util.Log
import com.sammykins.player.core.downloads.DownloadEngine
import com.sammykins.player.core.downloads.DownloadJobOwner
import com.sammykins.player.core.downloads.OriginalResponse
import com.sammykins.player.core.downloads.openDownloads
import okhttp3.Request

class ProbeApplication :
    Application(),
    DownloadJobOwner {
    override val downloadEngine: DownloadEngine by lazy {
        openDownloads(this) { original, offset, _ ->
            val server =
                probeDevice()
                    .refresh()
                    .servers()
                    .single { it.identifier == original.serverId }
                    .connect()
            val (title, partId) = original.partId.split(':', limit = 2)
            val part =
                server
                    .details(title)
                    .versions
                    .flatMap { it.parts }
                    .single { it.id == partId }
            val request =
                Request
                    .Builder()
                    .url(
                        server.partUrl(part, download = true),
                    ).header("Accept-Encoding", "identity")
            if (offset > 0) request.header("Range", "bytes=$offset-")
            val response = server.calls.newCall(request.build()).execute()
            Log.i("Probe", "Transfer offset=$offset status=${response.code}")
            OriginalResponse(
                response.code,
                response.header("Content-Range"),
                response.header("Content-Length")?.toLongOrNull(),
                response.header("Content-Encoding"),
                response.body.byteStream(),
                subtitles = server.subtitles(part),
            )
        }
    }
}
