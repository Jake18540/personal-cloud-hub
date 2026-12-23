package online.liukoushuiblog.hub.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import online.liukoushuiblog.hub.core.util.runCatchingCancellable
import online.liukoushuiblog.hub.data.model.*
import java.net.HttpURLConnection
import java.net.URL
import java.security.cert.X509Certificate
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.HttpsURLConnection

/**
 * 云中枢运维探针与健康监控仓库
 * 聚合真实端点探测、网络延迟测试、SSL证书生命周期检查与 VPS 硬件指标
 */
@Singleton
open class OpsRepository @Inject constructor() {

    private val json = Json { ignoreUnknownKeys = true }

    data class ProbeResult(
        val service: ServiceHealthDto,
        val sslCert: SslCertDto?
    )

    open suspend fun getHealthDashboardData(): Result<OpsHealthResponse> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            coroutineScope {
                // 1. 并发探测关键服务容器与 SSL 证书
                val haloDeferred = async { probeService("博客", "https://example.com/api/public/meta") }
                val todoDeferred = async { probeService("待办", "https://todo.example.com") }
                val memosDeferred = async { probeService("日记", "https://memos.example.com") }
                val kumaDeferred = async { probeService("Uptime Kuma", "https://kuma.example.com") }
                val noticeDeferred = async { probeService("Notice 管理端", "https://notice.example.com") }

                val remoteHardwareDeferred = async { fetchRemoteOpsJson() }

                val probeResults = listOf(
                    haloDeferred.await(),
                    todoDeferred.await(),
                    memosDeferred.await(),
                    kumaDeferred.await(),
                    noticeDeferred.await()
                )

                val services = probeResults.map { it.service }
                val sslCerts = probeResults.mapNotNull { it.sslCert }.distinctBy { it.domain }

                val remoteHardware = remoteHardwareDeferred.await()
                val telemetryTs = remoteHardware?.telemetryTimestamp?.takeIf { it > 0L }
                    ?: remoteHardware?.timestamp
                    ?: 0L

                OpsHealthResponse(
                    code = 200,
                    timestamp = System.currentTimeMillis() / 1000,
                    telemetryTimestamp = telemetryTs,
                    vps = remoteHardware?.vps,
                    probeResult = ClientProbeResult(
                        services = services,
                        sslCertificates = sslCerts
                    ),
                    backups = remoteHardware?.backups,
                    diskTrend = remoteHardware?.diskTrend,
                    offsiteBackup = remoteHardware?.offsiteBackup,
                    backupVerify = remoteHardware?.backupVerify
                )
            }
        }
    }

    private fun probeService(name: String, endpoint: String): ProbeResult {
        val startTime = System.currentTimeMillis()
        var status = "DOWN"
        var latencyMs: Long = 0
        var sslCert: SslCertDto? = null

        var connection: HttpURLConnection? = null
        try {
            val url = URL(endpoint)
            connection = url.openConnection() as HttpURLConnection
            connection.connectTimeout = 4000
            connection.readTimeout = 4000
            connection.instanceFollowRedirects = false
            connection.requestMethod = "GET"
            connection.setRequestProperty("User-Agent", "LiuKoushuiHub-OpsProbe")

            if (connection is HttpsURLConnection) {
                // 读取真实 X.509 证书计算到期天数
                connection.connect()
                val certs = connection.serverCertificates
                if (certs.isNotEmpty() && certs[0] is X509Certificate) {
                    val x509 = certs[0] as X509Certificate
                    val notAfter = x509.notAfter
                    val remainingMillis = notAfter.time - System.currentTimeMillis()
                    val days = (remainingMillis / (1000 * 60 * 60 * 24)).toInt().coerceAtLeast(0)
                    val issuer = x509.issuerX500Principal.name.substringAfter("CN=", "").substringBefore(",")
                    val certStatus = when {
                        days > 15 -> "HEALTHY"
                        days > 7 -> "WARNING"
                        else -> "CRITICAL"
                    }
                    sslCert = SslCertDto(
                        domain = url.host,
                        daysRemaining = days,
                        issuer = if (issuer.isNotBlank()) issuer else "Let's Encrypt",
                        status = certStatus
                    )
                }
            }

            val responseCode = connection.responseCode
            latencyMs = System.currentTimeMillis() - startTime
            status = if (responseCode in 200..399) "UP" else "DEGRADED"
        } catch (_: Exception) {
            latencyMs = System.currentTimeMillis() - startTime
            status = "DOWN"
        } finally {
            try { connection?.disconnect() } catch (_: Exception) {}
        }

        return ProbeResult(
            service = ServiceHealthDto(
                name = name,
                endpoint = endpoint,
                status = status,
                latencyMs = latencyMs
            ),
            sslCert = sslCert
        )
    }

    internal fun decodeRemoteOpsHealth(content: String): OpsRemoteHealthDto =
        json.decodeFromString<OpsRemoteHealthDto>(content)

    private fun fetchRemoteOpsJson(): OpsRemoteHealthDto? {
        var connection: HttpURLConnection? = null
        return try {
            val url = URL("https://example.com/app/ops_health.json")
            connection = url.openConnection() as HttpURLConnection
            connection.connectTimeout = 3000
            connection.readTimeout = 3000
            if (connection.responseCode == 200) {
                val content = connection.inputStream.bufferedReader().use { it.readText() }
                decodeRemoteOpsHealth(content)
            } else {
                try { connection.errorStream?.close() } catch (_: Exception) {}
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            try { connection?.disconnect() } catch (_: Exception) {}
        }
    }
}
