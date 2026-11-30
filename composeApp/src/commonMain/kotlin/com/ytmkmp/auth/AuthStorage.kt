package com.ytmkmp.auth

expect class AuthStorage {
    fun loadSession(): AuthSession?
    fun saveSession(session: AuthSession)
    fun clearSession()
}
