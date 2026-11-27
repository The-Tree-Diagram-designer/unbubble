package com.cognitivefirewall.android.platform.ondevice

import android.content.Context
import com.cognitivefirewall.android.freetier.law.LawEngine
import com.cognitivefirewall.android.freetier.law.LawPack
import com.cognitivefirewall.android.freetier.law.LawProgram118

/**
 * The launch law program (law v3.33, assets/freetier) for the debug FAKE student path. The real runtime
 * ([BundledStudentRuntime]) builds its own analyzer and checks each layer's pairing with the same law pack. Nothing leaves the phone.
 */
object ReadingAnalyzers {
    @Volatile private var law: LawProgram118? = null

    /** The launch law program, parsed once per process. */
    fun lawProgram(context: Context): LawProgram118 = law ?: synchronized(this) {
        law ?: LawProgram118(LawPack.parse(context.assets.open("freetier/" + LawEngine.LAUNCH_LAW_PACK).use { it.readBytes().toString(Charsets.UTF_8) }))
            .also { law = it }
    }
}
