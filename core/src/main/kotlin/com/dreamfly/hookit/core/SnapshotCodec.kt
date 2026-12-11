package com.dreamfly.hookit.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.Base64

object SnapshotCodec {
    const val MAX_ENCODED = 32768
    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    fun encode(snapshot: Snapshot): String {
        snapshot.validate()
        val bytes = ByteArrayOutputStream().apply {
            DataOutputStream(this).use { d ->
                d.writeInt(1); d.writeLong(snapshot.generation); d.writeBoolean(snapshot.enabled)
                val a = snapshot.adaptation; val f = a.fingerprint
                d.writeUTF(f.packageName); d.writeLong(f.userSerial); d.writeLong(f.versionCode)
                d.writeInt(f.signers.size); f.signers.forEach(d::writeUTF)
                d.writeInt(f.sources.size); f.sources.forEach { d.writeUTF(it.name); d.writeUTF(it.sha256) }
                d.writeUTF(a.descriptor); d.writeInt(a.resolverVersion)
                d.writeInt(snapshot.rules.size)
                snapshot.rules.forEach { r ->
                    d.writeUTF(r.id); d.writeBoolean(r.enabled); d.writeInt(r.priority)
                    d.writeUTF(r.action.name); d.writeUTF(r.replacement)
                    d.writeBoolean(r.argumentEquals != null); r.argumentEquals?.let(d::writeUTF)
                    d.writeUTF(r.failurePolicy.name)
                }
            }
        }.toByteArray()
        return (sha256(bytes) + ":" + Base64.getEncoder().encodeToString(bytes)).also { require(it.length <= MAX_ENCODED) }
    }

    fun decode(encoded: String): Snapshot {
        require(encoded.length in 66..MAX_ENCODED) { "配置大小无效" }
        require(encoded[64] == ':')
        val bytes = Base64.getDecoder().decode(encoded.substring(65))
        require(sha256(bytes) == encoded.substring(0, 64)) { "配置校验失败" }
        return DataInputStream(ByteArrayInputStream(bytes)).use { d ->
            require(d.readInt() == 1) { "未知配置协议" }
            val generation = d.readLong(); val enabled = d.readBoolean()
            val pkg = d.readUTF(); val userSerial = d.readLong(); val version = d.readLong()
            val signers = List(d.count(8)) { d.readUTF() }
            val sources = List(d.count(64)) { CodeSource(d.readUTF(), d.readUTF()) }
            val a = Adaptation(Fingerprint(pkg, userSerial, version, signers, sources), d.readUTF(), d.readInt())
            val rules = List(d.count(Contract.MAX_RULES)) {
                Rule(d.readUTF(), d.readBoolean(), d.readInt(), Action.valueOf(d.readUTF()), d.readUTF(),
                    if (d.readBoolean()) d.readUTF() else null, FailurePolicy.valueOf(d.readUTF()))
            }
            require(d.available() == 0) { "配置存在额外内容" }
            Snapshot(generation, enabled, a, rules).also(Snapshot::validate)
        }
    }
    private fun DataInputStream.count(max: Int) = readInt().also { require(it in 1..max) }
}
