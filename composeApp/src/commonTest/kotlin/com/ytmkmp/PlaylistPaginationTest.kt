package com.ytmkmp

import com.ytmkmp.api.InnerTubeClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PlaylistPaginationTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun extractsLegacyNextContinuationData() {
        val payload = json.parseToJsonElement(
            """
            {
              "continuations": [
                { "nextContinuationData": { "continuation": "LEGACY_TOKEN_100" } }
              ]
            }
            """.trimIndent(),
        ).jsonObject

        val ref = InnerTubeClient.extractNextContinuation(payload)
        assertNotNull(ref)
        assertEquals("LEGACY_TOKEN_100", ref.token)
        assertFalse(ref.isCommand)
    }

    @Test
    fun extractsModernContinuationItemRendererCommandToken() {
        val payload = json.parseToJsonElement(
            """
            {
              "onResponseReceivedActions": [
                {
                  "appendContinuationItemsAction": {
                    "continuationItems": [
                      {
                        "continuationItemRenderer": {
                          "trigger": "CONTINUATION_TRIGGER_ON_ITEM_SHOWN",
                          "continuationEndpoint": {
                            "continuationCommand": {
                              "token": "MODERN_CMD_TOKEN_200",
                              "request": "CONTINUATION_REQUEST_TYPE_BROWSE"
                            }
                          }
                        }
                      }
                    ]
                  }
                }
              ]
            }
            """.trimIndent(),
        ).jsonObject

        val ref = InnerTubeClient.extractNextContinuation(payload)
        assertNotNull(ref)
        assertEquals("MODERN_CMD_TOKEN_200", ref.token)
        assertTrue(ref.isCommand)
    }

    @Test
    fun prioritizesContinuationItemRendererOverUnrelatedNextContinuationData() {
        val payload = json.parseToJsonElement(
            """
            {
              "sectionListRenderer": {
                "continuations": [
                  { "nextContinuationData": { "continuation": "UNRELATED_SUGGESTIONS_TOKEN" } }
                ],
                "contents": [
                  {
                    "musicPlaylistShelfRenderer": {
                      "contents": [
                        {
                          "continuationItemRenderer": {
                            "continuationEndpoint": {
                              "continuationCommand": {
                                "token": "PLAYLIST_PAGE2_TOKEN"
                              }
                            }
                          }
                        }
                      ]
                    }
                  }
                ]
              }
            }
            """.trimIndent(),
        ).jsonObject

        val cmdOnly = InnerTubeClient.extractContinuationCommandOnly(payload)
        assertNotNull(cmdOnly)
        assertEquals("PLAYLIST_PAGE2_TOKEN", cmdOnly.token)
        assertTrue(cmdOnly.isCommand)

        val ref = InnerTubeClient.extractNextContinuation(payload)
        assertNotNull(ref)
        assertEquals("PLAYLIST_PAGE2_TOKEN", ref.token)
        assertTrue(ref.isCommand)
    }
}
