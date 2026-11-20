package com.asadtoast.aether.network

import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

object HydrusNetwork {

    private val logging = HttpLoggingInterceptor().apply {
        level = HttpLoggingInterceptor.Level.BASIC
    }

    private val client = OkHttpClient.Builder()
        .addInterceptor(logging)
        .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(10, java.util.concurrent.TimeUnit.MINUTES)
        .writeTimeout(10, java.util.concurrent.TimeUnit.MINUTES)
        .build()

    private val moshi = Moshi.Builder()
        .add(KotlinJsonAdapterFactory())
        .build()

    @Volatile
    private var currentApi: HydrusApiService? = null
    private var currentIp: String = ""
    private var currentPort: String = ""

    // centralized URL generator
    fun buildBaseUrl(address: String, port: String): String {
        val cleanAddress = address.trim()
        val cleanPort = port.trim()
        val hasProtocol = cleanAddress.startsWith("http://") || cleanAddress.startsWith("https://")
        val protocol = if (hasProtocol) "" else "http://"
        val portSuffix = if (cleanPort.isBlank() || cleanPort == "80" || cleanPort == "443") "" else ":$cleanPort"

        var fullUrl = "$protocol$cleanAddress$portSuffix"
        if (!fullUrl.endsWith("/")) fullUrl += "/"

        return fullUrl
    }

    @Synchronized
    fun getApi(ip: String, port: String): HydrusApiService {
        if (currentApi == null || currentIp != ip || currentPort != port) {
            currentIp = ip
            currentPort = port

            val dynamicBaseUrl = buildBaseUrl(ip, port)

            val retrofit = Retrofit.Builder()
                .baseUrl(dynamicBaseUrl)
                .client(client)
                .addConverterFactory(MoshiConverterFactory.create(moshi))
                .build()

            currentApi = retrofit.create(HydrusApiService::class.java)
        }
        return currentApi!!
    }

    // booru tag lookup
    val booruApi: BooruApiService by lazy {
        Retrofit.Builder()
            .baseUrl("https://danbooru.donmai.us/")
            .client(client)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(BooruApiService::class.java)
    }
}