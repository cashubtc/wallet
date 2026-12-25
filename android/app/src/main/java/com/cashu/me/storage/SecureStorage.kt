package com.cashu.me.storage

interface SecureStorage {
    fun loadString(key: String): String?
    fun saveString(key: String, value: String)
    fun delete(key: String)
    fun deletePrefix(prefix: String) = Unit
    fun contains(key: String): Boolean
}
