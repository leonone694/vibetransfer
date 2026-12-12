package com.freeftp.app.ui

import androidx.compose.runtime.*
import com.freeftp.app.engine.*
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.UUID

data class CloudService(val id: String, val description: String) {
    val title = when (id) {
        "s3" -> "Amazon S3 及兼容存储"
        else -> description.lineSequence().first().trim().takeIf { it.length in 1..60 } ?: id
    }
}

class CloudWizard(private val engine: RcloneProcess) {
    var services by mutableStateOf(listOf<CloudService>())
    var provider by mutableStateOf("")
    var question by mutableStateOf<JSONObject?>(null)
    var busy by mutableStateOf(false)
    var error by mutableStateOf("")
    var authUrl by mutableStateOf("")
    private var draft = ""
    private var control: RcloneControl? = null
    private var job: Job? = null
    private val scope = MainScope()

    fun load() {
        if (services.isNotEmpty() || busy) return
        runStep {
            val response = withContext(Dispatchers.IO) {
                engine.control(emptyMap()).use { it.call("config/providers") }
            }
            val list = response.getJSONArray("providers")
            val excluded = setOf("local","ftp","sftp","webdav","smb","alias","combine","crypt","union",
                "chunker","compress","hasher","cache","memory","fake","test","archive","combine","filefabric")
            services = List(list.length()) { index ->
                val item = list.getJSONObject(index)
                CloudService(item.getString("Name"), item.getString("Description"))
            }.filter { it.id !in excluded }.sortedBy { it.title.lowercase() }
            if (services.isEmpty()) error = "当前引擎未包含云存储服务"
        }
    }

    private fun runStep(block: suspend () -> Unit) {
        busy = true
        error = ""
        job = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (isActive) error = "配置失败，请检查输入和网络，或重新配置。"
            } finally {
                if (isActive) {
                    authUrl = ""
                    busy = false
                }
            }
        }
    }

    fun begin(name: String, vm: ServerEditViewModel, savedKey: String? = null) {
        val previousDraft = draft
        if (savedKey == draft) draft = ""
        reset()
        provider = name
        draft = UUID.randomUUID().toString()
        next("", vm, savedKey, previousDraft == savedKey)
    }

    fun next(answer: String, vm: ServerEditViewModel, savedKey: String? = null, discardOld: Boolean = false) {
        if (busy) return
        val key = draft
        val choice = vm.form.value.networkProxy
        val type = provider
        val previous = question
        val option = previous?.optJSONObject("Option")
        runStep {
            val rc = control ?: withContext(Dispatchers.IO) {
                engine.control(engine.cloudEnvironment(key) + com.freeftp.core.NetworkProxy.environment(
                    engine.proxy(choice), com.freeftp.core.Protocol.CLOUD)).also {
                    if (!isActive) it.close()
                }
            }.also { control = it }
            val watcher = scope.launch {
                while (isActive) {
                    rc.child.authUrls.poll()?.let { authUrl = it }
                    delay(200)
                }
            }
            val result = try {
                withContext(Dispatchers.IO) {
                    val opt = params("all" to true, "nonInteractive" to true)
                    if (previous != null) {
                        val value = if (option?.optBoolean("IsPassword") == true) engine.obscure(answer) else answer
                        opt.put("continue", true).put("state", previous.getString("State")).put("result", value)
                    }
                    val request = params("name" to "site", "type" to type,
                        "parameters" to JSONObject(), "opt" to opt)
                    var response = rc.call("config/create", request, 300_000)
                    if (savedKey != null) {
                        check(type == "drive" && engine.cloudFile(savedKey).isFile)
                        val saved = engine.control(engine.cloudEnvironment(savedKey)).use {
                            it.call("config/get", params("name" to "site"))
                        }
                        check(saved.getString("type") == type)
                        for (field in listOf("client_id", "client_secret")) {
                            check(response.getJSONObject("Option").getString("Name") == field)
                            val value = saved.getString(field)
                            check(value.isNotBlank())
                            opt.put("continue", true).put("state", response.getString("State")).put("result", value)
                            response = rc.call("config/create", request)
                        }
                        if (discardOld) engine.cloudFile(savedKey).delete()
                    }
                    response
                }
            } finally {
                watcher.cancel()
            }
            if (result.optString("Error").isNotBlank()) {
                error = "输入无效，请重新填写"
            } else if (result.optJSONObject("Option") != null) {
                question = result
            } else {
                check(result.optString("State").isEmpty() && engine.cloudFile(key).isFile)
                question = null
                vm.update { it.copy(host = type, username = type, password = key,
                    name = it.name.ifBlank { services.firstOrNull { entry -> entry.id == type }?.title ?: type }) }
                release()
            }
        }
    }

    private fun release() {
        val child = control
        control = null
        if (child != null) Thread { child.close() }.start()
    }

    fun saved() { draft = "" }

    fun reset() {
        job?.cancel()
        release()
        if (draft.isNotEmpty()) engine.cloudFile(draft).delete()
        draft = ""
        question = null
        authUrl = ""
        provider = ""
        error = ""
        busy = false
    }

    fun close() {
        reset()
        scope.cancel()
    }
}
