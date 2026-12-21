package com.project200.undabang.e2e

import android.app.Application
import android.content.Context
import com.google.common.truth.Truth.assertThat
import com.project200.data.api.ApiService
import com.project200.data.api.KakaoApiService
import com.project200.data.dto.BaseResponse
import com.project200.data.dto.GetMatchingMembersDto
import com.project200.data.dto.GetMatchingProfileDTO
import com.project200.data.dto.KakaoKeywordSearchResponse
import com.project200.data.dto.LocationDto
import com.project200.data.dto.PlaceDocument
import com.project200.feature.matching.MatchingFixtureEvidence
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonEncodingException
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifySequence
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import retrofit2.HttpException
import retrofit2.Response
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = Application::class)
class MatchingFeatureFixtureTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val api = mockk<ApiService>()
    private val catalog = mockk<KakaoApiService>()
    private val fixture = MatchingFeatureFixture(context, api, catalog)
    private val request =
        MaestroFeatureRequest(
            feature = "matching",
            flow = "matching-place-crud",
            runId = "0123456789abcdef",
            memberId = "member",
            parameters =
                JSONObject()
                    .put("MAESTRO_PEER_MEMBER_ID", "peer")
                    .put("MAESTRO_MATCHING_LEFT_TOP_LATITUDE", "38.0")
                    .put("MAESTRO_MATCHING_LEFT_TOP_LONGITUDE", "126.0")
                    .put("MAESTRO_MATCHING_RIGHT_BOTTOM_LATITUDE", "37.0")
                    .put("MAESTRO_MATCHING_RIGHT_BOTTOM_LONGITUDE", "127.0")
                    .put("MAESTRO_MATCHING_SEARCH_QUERY", "exercise")
                    .put("MAESTRO_MATCHING_CATALOG_PLACE_NAME", "catalog-place")
                    .put("MAESTRO_MATCHING_ROOM_ID", "42"),
        )

    @Before
    fun setUp() {
        val peer =
            GetMatchingMembersDto(
                memberId = "peer",
                profileThumbnailUrl = null,
                profileImageUrl = null,
                nickname = "peer-nickname",
                gender = "",
                birthDate = "",
                memberScore = 0,
                locations = listOf(LocationDto(1L, "peer-place", 37.55, 126.95)),
                preferredExercises = emptyList(),
            )
        val profile =
            GetMatchingProfileDTO(
                profileThumbnailUrl = null,
                profileImageUrl = null,
                nickname = peer.nickname,
                gender = "",
                birthDate = "",
                bio = null,
                yearlyExerciseDays = 0,
                exerciseCountInLast30Days = 0,
                exerciseScore = 0,
                preferredExercises = emptyList(),
            )
        val places = KakaoKeywordSearchResponse(listOf(PlaceDocument("catalog-place", "catalog-address", "", "126.95", "37.55")))
        coEvery { api.getMatchingMembers(38.0, 126.0, 37.0, 127.0) } returns BaseResponse(true, "OK", "", listOf(peer))
        coEvery { api.getMatchingProfile("peer") } returns BaseResponse(true, "OK", "", profile)
        coEvery { catalog.searchPlacesByKeyword("exercise", 37.55, 126.95) } returns places
        coEvery { catalog.searchPlacesByKeyword("exercise", 37.5666805, 126.9784147) } returns places
        coEvery { api.getExercisePlaces() } returns BaseResponse(true, "OK", "", emptyList())
    }

    @Test
    fun `회원 조회 오류는 원문 없이 HTTP 통신 파싱 기타 실패를 구분한다`() =
        runTest {
            val failures =
                listOf(
                    HttpException(Response.error<Unit>(503, RAW_DETAIL.toResponseBody())) to "matching_members_http_503",
                    SocketTimeoutException(RAW_DETAIL) to "matching_members_network_timeout",
                    IOException(RAW_DETAIL) to "matching_members_network_error",
                    JsonDataException(RAW_DETAIL) to "matching_members_parse_error",
                    JsonEncodingException(RAW_DETAIL) to "matching_members_parse_error",
                    EOFException(RAW_DETAIL) to "matching_members_parse_error",
                    IllegalStateException(RAW_DETAIL) to "matching_members_unexpected",
                )
            for ((exception, reason) in failures) {
                coEvery { api.getMatchingMembers(38.0, 126.0, 37.0, 127.0) } throws exception
                assertPrepareFailure(reason)
            }
            coVerify(exactly = failures.size) { api.getMatchingMembers(38.0, 126.0, 37.0, 127.0) }
            coVerify(exactly = 0) { api.getMatchingProfile(any()) }
        }

    @Test
    fun `회원 위치와 권한 거부 기본 위치의 검색은 같은 카탈로그 단계를 사용한다`() =
        runTest {
            coEvery { catalog.searchPlacesByKeyword("exercise", 37.5666805, 126.9784147) } throws IOException(RAW_DETAIL)
            assertPrepareFailure("matching_catalog_network_error")

            coEvery { catalog.searchPlacesByKeyword("exercise", 37.55, 126.95) } throws IOException(RAW_DETAIL)
            assertPrepareFailure("matching_catalog_network_error")

            coVerifySequence {
                catalog.searchPlacesByKeyword("exercise", 37.55, 126.95)
                catalog.searchPlacesByKeyword("exercise", 37.5666805, 126.9784147)
                catalog.searchPlacesByKeyword("exercise", 37.55, 126.95)
            }
            coVerify(exactly = 0) { api.getExercisePlaces() }
        }

    @Test
    fun `프로필 장소 방 실패는 각 조회에서 중단하고 방 조회 실패 뒤 정리는 서버를 변경하지 않는다`() =
        runTest {
            coEvery { api.getChattingRooms() } throws EOFException(RAW_DETAIL)
            assertPrepareFailure("matching_rooms_parse_error")
            fixture.cleanup(request)

            coEvery { api.getExercisePlaces() } throws SocketTimeoutException(RAW_DETAIL)
            assertPrepareFailure("matching_places_network_timeout")

            coEvery { api.getMatchingProfile("peer") } throws IOException(RAW_DETAIL)
            assertPrepareFailure("matching_profile_network_error")

            coVerifySequence {
                api.getMatchingMembers(38.0, 126.0, 37.0, 127.0)
                api.getMatchingProfile("peer")
                api.getExercisePlaces()
                api.getChattingRooms()
                api.getMatchingMembers(38.0, 126.0, 37.0, 127.0)
                api.getMatchingProfile("peer")
                api.getExercisePlaces()
                api.getMatchingMembers(38.0, 126.0, 37.0, 127.0)
                api.getMatchingProfile("peer")
            }
        }

    @Test
    fun `기존 준비 오류와 응답 및 조건 검증 오류는 다시 분류하지 않는다`() =
        runTest {
            val existing = MaestroSetupFailure("matching_existing_peer_room_required")
            coEvery { api.getChattingRooms() } throws existing
            assertThat(assertPrepareFailure(existing.reason)).isSameInstanceAs(existing)

            coEvery { api.getExercisePlaces() } returns BaseResponse(false, RAW_DETAIL, RAW_DETAIL)
            assertPrepareFailure("matching_api_read_failed")

            coEvery { api.getMatchingMembers(38.0, 126.0, 37.0, 127.0) } returns BaseResponse(true, "OK", "", emptyList())
            assertPrepareFailure("matching_peer_unavailable")
        }

    @Test
    fun `준비 조회 취소는 원본을 전달하고 상태 파일을 만들지 않는다`() =
        runTest {
            val cancellation = CancellationException("cancelled")
            coEvery { api.getMatchingProfile("peer") } throws cancellation

            val failure = runCatching { fixture.prepare(request) }.exceptionOrNull()

            assertThat(failure).isSameInstanceAs(cancellation)
            assertNoPrivateFiles()
        }

    private suspend fun assertPrepareFailure(reason: String): MaestroSetupFailure {
        val failure =
            try {
                fixture.prepare(request)
                throw AssertionError("준비 실패를 반환하지 않았습니다")
            } catch (failure: MaestroSetupFailure) {
                failure
            }
        assertThat(failure.reason).isEqualTo(reason)
        assertThat(failure.message).isEqualTo(reason)
        assertThat(failure.cause).isNull()
        assertThat(failure.suppressedExceptions).isEmpty()
        assertNoPrivateFiles()
        return failure
    }

    private fun assertNoPrivateFiles() {
        assertThat(File(context.filesDir, "maestro-matching-state.json").exists()).isFalse()
        assertThat(File(context.filesDir, MatchingFixtureEvidence.FILE_NAME).exists()).isFalse()
    }

    private companion object {
        const val RAW_DETAIL = "test-detail-not-for-results"
    }
}
