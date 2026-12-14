package com.dsann.quantune.windows

import com.google.gson.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class DesktopExploreBrowseTest {
    @Test
    fun parsesHomeShelfSongsBrowseCardsAndContinuationTokens() {
        val root = JsonParser.parseString(
            """
            {
              "contents": {
                "sectionListRenderer": {
                  "contents": [
                    {
                      "musicCarouselShelfRenderer": {
                        "header": {
                          "musicCarouselShelfBasicHeaderRenderer": {
                            "title": { "simpleText": "Fresh picks" },
                            "moreContentButton": {
                              "buttonRenderer": {
                                "navigationEndpoint": {
                                  "browseEndpoint": {
                                    "browseId": "MUSIC_BROWSE_FRESH",
                                    "params": "browse-params"
                                  }
                                }
                              }
                            }
                          }
                        },
                        "contents": [
                          {
                            "musicTwoRowItemRenderer": {
                              "title": { "runs": [{ "text": "Artist One" }] },
                              "subtitle": { "runs": [{ "text": "Artist" }] },
                              "navigationEndpoint": {
                                "browseEndpoint": { "browseId": "UCARTIST000001" }
                              }
                            }
                          },
                          {
                            "musicTwoRowItemRenderer": {
                              "title": { "runs": [{ "text": "Song One" }] },
                              "subtitle": { "runs": [{ "text": "Artist One" }] },
                              "navigationEndpoint": {
                                "watchEndpoint": { "videoId": "abcdefghijk" }
                              }
                            }
                          }
                        ],
                        "continuations": [
                          { "nextContinuationData": { "continuation": "shelf-next" } }
                        ]
                      }
                    }
                  ],
                  "continuations": [
                    { "nextContinuationData": { "continuation": "home-next" } }
                  ]
                }
              },
              "chipCloudRenderer": {
                "chips": [
                  {
                    "chipCloudChipRenderer": {
                      "text": { "simpleText": "Mood" },
                      "navigationEndpoint": {
                        "browseEndpoint": {
                          "browseId": "FEmusic_moods_and_genres",
                          "params": "mood-params"
                        }
                      }
                    }
                  }
                ]
              }
            }
            """.trimIndent()
        ).asJsonObject

        val page = DesktopInnerTubeService().parseExplorePage(root)
        val section = page.sections.single()

        assertEquals("Fresh picks", section.title)
        assertEquals(listOf("abcdefghijk"), section.tracks.map { it.id })
        assertEquals("MUSIC_BROWSE_FRESH", section.browseId)
        assertEquals("browse-params", section.params)
        assertEquals("shelf-next", section.continuationToken)
        assertEquals("UCARTIST000001", section.links.single().browseId)
        assertEquals("Artist One", section.links.single().title)
        assertEquals("home-next", page.continuationToken)
        assertEquals("FEmusic_moods_and_genres", page.categories.single().browseId)
        assertEquals("mood-params", page.categories.single().params)
    }

    @Test
    fun parsesArtistAndAlbumDetailHeadersAndSections() {
        val root = JsonParser.parseString(
            """
            {
              "header": {
                "musicImmersiveHeaderRenderer": {
                  "title": { "runs": [{ "text": "Example Artist" }] },
                  "description": { "simpleText": "Artist description" }
                }
              },
              "contents": {
                "sectionListRenderer": {
                  "contents": [
                    {
                      "musicShelfRenderer": {
                        "title": { "simpleText": "Top songs" },
                        "contents": [
                          {
                            "musicTwoRowItemRenderer": {
                              "title": { "runs": [{ "text": "Track" }] },
                              "subtitle": { "runs": [{ "text": "Example Artist" }] },
                              "navigationEndpoint": {
                                "watchEndpoint": { "videoId": "lmnopqrstuv" }
                              }
                            }
                          }
                        ]
                      }
                    }
                  ]
                }
              }
            }
            """.trimIndent()
        ).asJsonObject

        val page = DesktopInnerTubeService().parseExplorePage(root)

        assertEquals("Example Artist", page.title)
        assertEquals("Artist description", page.description)
        assertEquals("Top songs", page.sections.single().title)
        assertEquals("lmnopqrstuv", page.sections.single().tracks.single().id)
    }

    @Test
    fun keepsFallbackTitleForBrowsePagesWithoutHeader() {
        val root = JsonParser.parseString("""{"contents":{"sectionListRenderer":{"contents":[]}}}""")
            .asJsonObject
        val page = DesktopInnerTubeService().parseExplorePage(root, "Browse category")
        assertEquals("Browse category", page.title)
        assertNotNull(page.sections)
    }
}
