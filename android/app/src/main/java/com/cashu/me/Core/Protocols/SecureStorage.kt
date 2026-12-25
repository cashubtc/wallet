package com.cashu.me.Core.Protocols

interface SecureStorage {
    fun loadString(key: String): String?
    fun saveString(key: String, value: String)
    fun delete(key: String)
    fun deletePrefix(prefix: String) = Unit
    fun contains(key: String): Boolean
}
