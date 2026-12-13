package com.example.autodiagnostic.data.account

import android.content.res.AssetManager
import org.json.JSONObject

internal data class RegistrationConsent(val version: String, val sections: List<Pair<String, String>>) {
    companion object {
        fun load(assets: AssetManager): RegistrationConsent {
            val document = assets.open("registration-consent.json").bufferedReader().use { JSONObject(it.readText()) }
            val sections = document.getJSONArray("sections")
            return RegistrationConsent(
                version = document.getString("version"),
                sections = List(sections.length()) { index ->
                    val section = sections.getJSONObject(index)
                    section.getString("title") to section.getString("body")
                }
            )
        }
    }
}
