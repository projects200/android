package com.project200.undabang.e2e

import android.app.Application
import android.content.Context
import android.net.Uri
import android.util.Base64
import com.google.common.truth.Truth.assertThat
import com.project200.data.api.ApiService
import com.project200.data.datasource.ExerciseImageFileStore
import com.project200.data.datasource.TimerLocalDataSource
import com.project200.data.dto.BaseResponse
import com.project200.data.dto.CustomTimerDetailStepDTO
import com.project200.data.dto.CustomTimerSummaryDTO
import com.project200.data.dto.DeleteTimerRequestDTO
import com.project200.data.dto.GetCustomTimerDetailDTO
import com.project200.data.dto.GetCustomTimerListDTO
import com.project200.data.dto.GetIsRegisteredData
import com.project200.data.dto.TimerMutationResponseDTO
import com.project200.data.impl.AuthRepositoryImpl
import com.project200.data.local.PreferenceManager
import com.project200.data.local.entity.CustomTimerEntity
import com.project200.data.local.entity.SyncState
import com.project200.domain.manager.SessionDataCleaner
import com.project200.domain.usecase.ClearSessionUseCase
import com.project200.domain.usecase.LoginSessionUseCase
import com.project200.undabang.oauth.AuthManager
import com.project200.undabang.oauth.AuthStateManager
import com.project200.undabang.oauth.TokenRefreshResult
import com.project200.undabang.oauth.config.CognitoConfig
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.AuthorizationServiceDiscovery
import net.openid.appauth.ResponseTypeValues
import net.openid.appauth.TokenResponse
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import retrofit2.HttpException
import retrofit2.Response
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = Application::class)
class MaestroOfflineRecoveryTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val api = mockk<ApiService>()
    private val config = mockk<CognitoConfig>()
    private val stateManager = mockk<AuthStateManager>()
    private val authManager = mockk<AuthManager>()
    private val dataCleaner = mockk<SessionDataCleaner>()
    private val commonCleaner = mockk<MaestroFixtureCleaner>(relaxed = true)
    private val preferences = PreferenceManager(context)
    private val protocol = MaestroSetupProtocol(context)
    private val local = mockk<TimerLocalDataSource>()
    private val exerciseObserver = mockk<MaestroOfflineExerciseFixture>(relaxed = true)
    private val exerciseCases = mockk<MaestroOfflineExerciseCases>()
    private val sessionCases = mockk<MaestroOfflineSessionCases>()
    private val transport = mockk<MaestroOfflineTransport>(relaxed = true)
    private val offline = MaestroOfflineFixtures(api, context, local, exerciseObserver, exerciseCases, sessionCases, transport)

    // 실제 AuthRepository가 clearAll을 호출하면 pending 증거가 사라지는 경계를 감지합니다.
    private val pending = mutableListOf("pending-create", "pending-update", "pending-delete")
    private val run =
        MaestroOfflineRun(
            "0123456789abcdef0123456789abcdef",
            LocalDateTime.of(2026, 1, 1, 9, 0),
            LocalDateTime.of(2026, 1, 1, 10, 0),
            MaestroOfflineTimerInput(45, 75, "offline-step"),
        )
    private val feature =
        MaestroFeatureRequest(
            "offline",
            "offline-timers-online",
            run.id,
            MEMBER,
            JSONObject()
                .put("startedAt", run.startedAt.toString())
                .put("endedAt", run.endedAt.toString())
                .put("initialSeconds", "45")
                .put("updatedSeconds", "75")
                .put("stepName", "offline-step"),
        )
    private val recoveryFile = File(context.filesDir, "maestro-feature-recovery.json")
    private val resultFile = File(context.filesDir, "maestro-result.json")
    private lateinit var trusted: AuthorizationServiceConfiguration
    private lateinit var savedState: AuthState
    private var current = AuthState()
    private lateinit var bootstrap: MaestroSessionBootstrap
    private lateinit var loginSession: LoginSessionUseCase
    private lateinit var coordinator: MaestroSetupCoordinator
    private lateinit var recoveryBytes: ByteArray

    @Before
    fun setUp() {
        every { local.currentMemberId() } returns MEMBER
        protocol.deleteRequest()
        protocol.clearOutputs()
        protocol.completeFeatureRecovery()
        preferences.completePendingLogin()
        preferences.saveMemberId(MEMBER, null)
        every { config.cognitoRegion } returns "test-region"
        every { config.cognitoUserPoolId } returns "test-pool"
        every { config.cognitoAppClientId } returns CLIENT
        every { config.issuerUri } returns ISSUER
        every { config.redirectUri } returns "com.project200.undabang://callback"
        trusted =
            AuthorizationServiceConfiguration(
                AuthorizationServiceDiscovery(
                    JSONObject()
                        .put("issuer", ISSUER)
                        .put("authorization_endpoint", "$ISSUER/authorize")
                        .put("token_endpoint", "$ISSUER/token")
                        .put("jwks_uri", "$ISSUER/keys")
                        .put("response_types_supported", JSONArray().put("code"))
                        .put("subject_types_supported", JSONArray().put("public"))
                        .put("id_token_signing_alg_values_supported", JSONArray().put("RS256")),
                ),
            )
        savedState = authorizedState()
        mockkStatic(AuthorizationServiceConfiguration::class)
        every { AuthorizationServiceConfiguration.fetchFromIssuer(any(), any()) } answers {
            secondArg<AuthorizationServiceConfiguration.RetrieveConfigurationCallback>()
                .onFetchConfigurationCompleted(trusted, null)
        }
        every { stateManager.getCurrent() } answers { current }
        every { stateManager.clearAuthState() } answers { current = AuthState() }
        every { stateManager.update(any<AuthorizationResponse>(), any()) } answers {
            current.update(firstArg<AuthorizationResponse>(), null)
        }
        every { stateManager.update(any<TokenResponse>(), any()) } answers {
            current.update(firstArg<TokenResponse>(), null)
        }
        coEvery { authManager.refreshAccessToken() } coAnswers {
            val refreshed = tokens(checkNotNull(current.lastAuthorizationResponse), "refreshed-token")
            current.update(refreshed, null)
            TokenRefreshResult.Success(refreshed)
        }
        coEvery { dataCleaner.hasStoredData() } coAnswers { pending.isNotEmpty() }
        coEvery { dataCleaner.clearAll() } coAnswers { pending.clear() }
        coEvery { dataCleaner.clearForAccountAdoption(any(), any(), any()) } coAnswers {
            assertThat(firstArg<Boolean>()).isFalse()
            if (!secondArg<() -> Boolean>().invoke() || pending.isNotEmpty()) {
                false
            } else {
                thirdArg<() -> Unit>().invoke()
                true
            }
        }
        val imageFileStore = ExerciseImageFileStore(context)
        val repository = AuthRepositoryImpl(api, preferences, stateManager, dataCleaner, UnconfinedTestDispatcher(), imageFileStore)
        val registrationCheck =
            MaestroRegistrationCheck(
                api,
                preferences,
                stateManager,
                dataCleaner,
                UnconfinedTestDispatcher(),
                imageFileStore,
            )
        loginSession =
            LoginSessionUseCase(
                repository,
                ClearSessionUseCase(repository, mockk(relaxed = true), mockk(relaxed = true), dataCleaner, mockk(relaxed = true)),
            )
        bootstrap = MaestroSessionBootstrap(config, stateManager, authManager, repository, registrationCheck, loginSession, preferences)
        coordinator = MaestroSetupCoordinator(protocol, bootstrap, commonCleaner, mapOf("offline" to offline), offline)
        coEvery { api.getIsRegistered() } returns success(GetIsRegisteredData(MEMBER, true))
        coEvery { api.getExerciseList(run.startedAt.toLocalDate()) } returns success(emptyList())
        coEvery { api.getCustomTimerList() } returns
            success(GetCustomTimerListDTO(1, listOf(CustomTimerSummaryDTO(1, run.createdTimer))))
        coEvery { api.getCustomTimer(1) } returns
            success(GetCustomTimerDetailDTO(1, run.createdTimer, 1, listOf(CustomTimerDetailStepDTO(2, "offline-step", 0, 45))))
        coEvery { api.deleteCustomTimer(1, DeleteTimerRequestDTO()) } returns
            BaseResponse(false, "SERVER_ERROR", "private diagnostic")
        protocol.markFeatureRecovery(feature)
        File(context.filesDir, "maestro-offline-state.json").writeText(
            JSONObject()
                .put("memberId", MEMBER)
                .put("runId", feature.runId)
                .put("flow", feature.flow)
                .put("parameters", feature.parameters)
                .put("baselineLocalIds", JSONArray())
                .toString(),
        )
        recoveryBytes = recoveryFile.readBytes()
    }

    @After
    fun tearDown() {
        unmockkStatic(AuthorizationServiceConfiguration::class)
        protocol.deleteRequest()
        protocol.clearOutputs()
        protocol.completeFeatureRecovery()
        preferences.clearMemberId()
        preferences.completePendingLogin()
        File(context.filesDir, "maestro-offline-state.json").delete()
    }

    @Test
    fun `운동 대기 보호가 실패하면 원 복구 파일과 회원을 보존하고 모든 서버 삭제를 막는다`() =
        runTest {
            coEvery { exerciseObserver.requireSafeCleanup(MEMBER, any(), any()) } throws
                MaestroSetupFailure("offline_exercise_cleanup_unsafe")
            writeCleanup()
            coordinator.consumeRequest()
            assertFailure("offline_exercise_cleanup_unsafe")
            assertPreserved()
            coVerify(exactly = 0) { api.deleteExerciseRecord(any()) }
            coVerify(exactly = 0) { api.deleteCustomTimer(any(), any()) }
            coVerify(exactly = 0) { commonCleaner.clean(any(), any()) }
        }

    @Test
    fun `실제 인증 저장소와 서버 삭제 실패를 거쳐도 pending과 회원과 원 ownership이 남는다`() =
        runTest {
            // 이전 실패로 토큰이 없어도 회원 경계는 남아 있어야 합니다.
            writeCleanup()

            coordinator.consumeRequest()

            assertFailure("fixture_delete_failed")
            assertPreserved()
            coVerify(exactly = 1) { authManager.refreshAccessToken() }
            coVerify(exactly = 1) { api.getIsRegistered() }
            coVerify(exactly = 1) { api.deleteCustomTimer(1, DeleteTimerRequestDTO()) }
            coVerify(exactly = 0) { commonCleaner.clean(any(), any()) }
            assertThat(current.isAuthorized).isFalse()
            assertThat(current.refreshToken).isNull()

            // 보존된 회원과 동일한 자격 증명으로 재시도하면 실제 정리 완료 뒤에만 세션을 지웁니다.
            coEvery { api.deleteCustomTimer(1, DeleteTimerRequestDTO()) } returns success(TimerMutationResponseDTO())
            writeCleanup()
            coordinator.consumeRequest()

            assertThat(result().getString("status")).isEqualTo("cleaned")
            assertThat(preferences.getMemberId()).isNull()
            assertThat(recoveryFile.exists()).isFalse()
            assertThat(pending).containsExactly("pending-create", "pending-update", "pending-delete")
            coVerify(exactly = 0) { dataCleaner.clearAll() }
            coVerify(exactly = 2) { api.getIsRegistered() }
            coVerify(exactly = 2) { api.deleteCustomTimer(1, DeleteTimerRequestDTO()) }
            coVerify(exactly = 1) { commonCleaner.clean(any(), any()) }
        }

    @Test
    fun `실제 등록 응답이 다른 회원이면 로컬 회원 교체나 서버 삭제를 허가하지 않는다`() =
        runTest {
            coEvery { api.getIsRegistered() } returns success(GetIsRegisteredData("other-member", true))
            writeCleanup()

            coordinator.consumeRequest()

            assertFailure("member_mismatch")
            assertPreserved()
            coVerify(exactly = 1) { authManager.refreshAccessToken() }
            coVerify(exactly = 1) { api.getIsRegistered() }
            assertNoFixtureCalls()
        }

    @Test
    fun `저장된 로컬 회원이 요청과 다르면 자격 증명을 복원하거나 갱신하지 않는다`() =
        runTest {
            preferences.saveMemberId("other-local-member", null)
            writeCleanup()

            coordinator.consumeRequest()

            assertFailure("member_mismatch")
            assertPreserved("other-local-member")
            coVerify(exactly = 0) { authManager.refreshAccessToken() }
            coVerify(exactly = 0) { api.getIsRegistered() }
            verify(exactly = 0) { stateManager.update(any<AuthorizationResponse>(), any()) }
            assertNoFixtureCalls()
        }

    @Test
    fun `cleanup ownership이 다른 실행이면 인증 복원보다 먼저 거절한다`() =
        runTest {
            writeCleanup(feature.copy(runId = "ffffffffffffffffffffffffffffffff"))

            coordinator.consumeRequest()

            assertFailure("feature_recovery_owner_mismatch")
            assertPreserved()
            coVerify(exactly = 0) { authManager.refreshAccessToken() }
            coVerify(exactly = 0) { api.getIsRegistered() }
            verify(exactly = 0) { stateManager.update(any<AuthorizationResponse>(), any()) }
            assertNoFixtureCalls()
        }

    @Test
    fun `cleanup ownership이 없으면 같은 로컬 회원만으로 서버 삭제를 허가하지 않는다`() =
        runTest {
            protocol.completeFeatureRecovery()
            writeCleanup()

            coordinator.consumeRequest()

            assertFailure("feature_recovery_missing")
            assertThat(preferences.getMemberId()).isEqualTo(MEMBER)
            assertThat(pending).hasSize(3)
            coVerify(exactly = 0) { dataCleaner.clearAll() }
            coVerify(exactly = 0) { authManager.refreshAccessToken() }
            assertNoFixtureCalls()
        }

    @Test
    fun `등록 조회 실패와 누락 본문과 미가입은 로컬 회원이나 pending을 바꾸지 않는다`() =
        runTest {
            for ((response, reason) in listOf(
                BaseResponse<GetIsRegisteredData>(false, "SERVER_ERROR", "private diagnostic") to "registration_business_error",
                BaseResponse<GetIsRegisteredData>(true, "OK", "") to "registration_response_missing",
                success(GetIsRegisteredData(MEMBER, false)) to "registration_unregistered",
                success(GetIsRegisteredData("", true)) to "registration_member_id_missing",
            )) {
                coEvery { api.getIsRegistered() } returns response
                writeCleanup()

                coordinator.consumeRequest()

                assertFailure(reason)
                assertPreserved()
            }
            assertNoFixtureCalls()
        }

    @Test
    fun `등록 조회 예외도 인증 성공으로 대체하지 않고 복구 증거를 보존한다`() =
        runTest {
            coEvery { api.getIsRegistered() } throws IOException("private diagnostic")
            writeCleanup()

            coordinator.consumeRequest()

            assertFailure("registration_network_error")
            assertPreserved()
            assertThat(current.isAuthorized).isFalse()
            assertNoFixtureCalls()
        }

    @Test
    fun `토큰 갱신 실패 응답이나 취소는 등록 조회와 서버 삭제를 허가하지 않는다`() =
        runTest {
            coEvery { authManager.refreshAccessToken() } returns TokenRefreshResult.NoRefreshToken
            writeCleanup()
            coordinator.consumeRequest()
            assertFailure("refresh_token_missing")
            assertPreserved()

            coEvery { authManager.refreshAccessToken() } throws CancellationException("private diagnostic")
            writeCleanup()
            coordinator.consumeRequest()
            assertFailure("setup_failed")
            assertPreserved()
            coVerify(exactly = 0) { api.getIsRegistered() }
            assertNoFixtureCalls()
        }

    @Test
    fun `예상 밖 갱신 예외는 세션 단계만 남기고 복구와 미전송 데이터를 보존한다`() =
        runTest {
            val secret = "synthetic-private-refresh-error"
            coEvery { authManager.refreshAccessToken() } throws IOException(secret)
            writeCleanup()

            coordinator.consumeRequest()

            assertFailure("setup_session_failed")
            assertThat(resultFile.readText()).doesNotContain(secret)
            assertThat(result().getJSONArray("cleanupFailures").length()).isEqualTo(0)
            assertPreserved()
            assertThat(current.isAuthorized).isFalse()
            coVerify(exactly = 0) { api.getIsRegistered() }
            assertNoFixtureCalls()
        }

    @Test
    fun `갱신 네트워크 오류는 비공개 상세 없이 구분하고 복구와 회원 경계를 보존한다`() =
        runTest {
            val template = AuthorizationException.GeneralErrors.NETWORK_ERROR
            val exception =
                AuthorizationException(
                    template.type,
                    template.code,
                    "invalid_grant",
                    "private-token private-member",
                    Uri.parse("https://private.example.test/private-token"),
                    IOException("private-cause private-token"),
                )
            coEvery { authManager.refreshAccessToken() } returns TokenRefreshResult.Error(exception)
            writeCleanup()

            coordinator.consumeRequest()

            assertFailure("refresh_network_error")
            val output = result()
            assertThat(output.length()).isEqualTo(3)
            assertThat(output.getJSONArray("cleanupFailures").length()).isEqualTo(0)
            assertPreserved()
            coVerify(exactly = 0) { api.getIsRegistered() }
            coVerify(exactly = 0) { dataCleaner.clearForAccountAdoption(any(), any(), any()) }
            assertNoFixtureCalls()
        }

    @Test
    fun `갱신 성공 응답만 있고 현재 토큰이 쓸 수 없으면 등록이나 삭제를 하지 않는다`() =
        runTest {
            val authorization = checkNotNull(savedState.lastAuthorizationResponse)
            val invalidStates =
                listOf(AuthState()) +
                    listOf(null to "refreshed-token", " " to "refreshed-token", jwt() to null, jwt() to " ").map { (id, refresh) ->
                        AuthState().apply {
                            update(authorization, null)
                            update(tokens(authorization, refresh, id), null)
                        }
                    }
            for (invalid in invalidStates) {
                coEvery { authManager.refreshAccessToken() } coAnswers {
                    current = invalid
                    TokenRefreshResult.Success(checkNotNull(savedState.lastTokenResponse))
                }
                writeCleanup()

                coordinator.consumeRequest()

                assertFailure("refresh_state_invalid")
                assertPreserved()
            }
            coVerify(exactly = 0) { api.getIsRegistered() }
            assertNoFixtureCalls()
        }

    @Test
    fun `다른 client의 가져온 인증은 신뢰 검증에서 실패하고 회원을 지우지 않는다`() =
        runTest {
            writeCleanup(state = authorizedState("foreign-client"))

            coordinator.consumeRequest()

            assertFailure("untrusted_session")
            assertPreserved()
            coVerify(exactly = 0) { authManager.refreshAccessToken() }
            coVerify(exactly = 0) { api.getIsRegistered() }
            assertNoFixtureCalls()
        }

    @Test
    fun `유효한 현재 인증은 cleanup에서 재가져오지 않고 실제 갱신과 등록 검증을 거친다`() =
        runTest {
            current = authorizedState()
            writeCleanup()

            coordinator.consumeRequest()

            assertFailure("fixture_delete_failed")
            assertPreserved()
            coVerify(exactly = 1) { authManager.refreshAccessToken() }
            coVerify(exactly = 1) { api.getIsRegistered() }
            verify(exactly = 0) { stateManager.update(any<AuthorizationResponse>(), any()) }
            verify(exactly = 0) { stateManager.update(any<TokenResponse>(), any()) }
        }

    @Test
    fun `관찰 중 실제 서버 읽기 실패도 회원과 pending과 ownership을 보존한다`() =
        runTest {
            current = authorizedState()
            coEvery { api.getCustomTimerList() } returns BaseResponse(false, "SERVER_ERROR", "private diagnostic")
            writeObservation()

            coordinator.consumeRequest()

            assertFailure("fixture_read_failed")
            assertPreserved()
            coVerify(exactly = 1) { authManager.refreshAccessToken() }
            coVerify(exactly = 1) { api.getIsRegistered() }
            coVerify(exactly = 0) { api.deleteCustomTimer(any(), any()) }
            coVerify(exactly = 0) { commonCleaner.clean(any(), any()) }
            verify(exactly = 0) { stateManager.update(any<AuthorizationResponse>(), any()) }
            verify(exactly = 0) { stateManager.update(any<TokenResponse>(), any()) }
            assertThat(current.isAuthorized).isFalse()
        }

    @Test
    fun `관찰의 실제 등록 응답이 다르면 로컬 회원을 교체하지 않고 관찰을 거절한다`() =
        runTest {
            current = authorizedState()
            coEvery { api.getIsRegistered() } returns success(GetIsRegisteredData("other-member", true))
            writeObservation()

            coordinator.consumeRequest()

            assertFailure("member_mismatch")
            assertPreserved()
            coVerify(exactly = 1) { api.getIsRegistered() }
            assertNoFixtureCalls()
        }

    @Test
    fun `정상 관찰은 현재 인증을 실제 검증하고 회원과 pending과 ownership을 유지한다`() =
        runTest {
            current = authorizedState()
            coEvery { api.getCustomTimerList() } returns
                success(
                    GetCustomTimerListDTO(
                        2,
                        listOf(CustomTimerSummaryDTO(1, run.createdTimer), CustomTimerSummaryDTO(2, run.updatedTimer)),
                    ),
                )
            coEvery { api.getCustomTimer(2) } returns
                success(
                    GetCustomTimerDetailDTO(
                        2,
                        run.updatedTimer,
                        1,
                        listOf(CustomTimerDetailStepDTO(3, "offline-step", 0, 75)),
                    ),
                )
            writeObservation()

            coordinator.consumeRequest()

            assertThat(result().getString("status")).isEqualTo("observed")
            assertPreserved()
            assertThat(current.isAuthorized).isTrue()
            assertThat(current.refreshToken).isEqualTo("refreshed-token")
            coVerify(exactly = 1) { authManager.refreshAccessToken() }
            coVerify(exactly = 1) { api.getIsRegistered() }
            coVerify(exactly = 0) { api.deleteCustomTimer(any(), any()) }
            coVerify(exactly = 0) { commonCleaner.clean(any(), any()) }
            verify(exactly = 0) { stateManager.update(any<AuthorizationResponse>(), any()) }
            verify(exactly = 0) { stateManager.update(any<TokenResponse>(), any()) }
            verify(exactly = 0) { stateManager.clearAuthState() }
        }

    @Test
    fun `단절 중 식별자 관찰도 현재 인증이 없으면 Room을 읽지 않는다`() =
        runTest {
            current = AuthState()
            File(context.filesDir, "maestro-request.json").writeText(
                JSONObject()
                    .put("operation", "feature-observe")
                    .put("feature", feature.feature)
                    .put("flow", feature.flow)
                    .put("runId", feature.runId)
                    .put("memberId", MEMBER)
                    .put("parameters", JSONObject(feature.parameters.toString()).put("stage", "timers-local-created"))
                    .toString(),
            )

            coordinator.consumeRequest()

            assertFailure("untrusted_session")
            assertPreserved()
            coVerify(exactly = 0) { local.getCustomTimers(MEMBER) }
            coVerify(exactly = 0) { authManager.refreshAccessToken() }
            assertNoFixtureCalls()
        }

    @Test
    fun `단절 중 식별자 관찰은 현재 회원과 ownership을 검증하고 서버 인증이나 변경을 하지 않는다`() =
        runTest {
            current = authorizedState()
            coEvery { local.getCustomTimers(MEMBER) } returns
                listOf(
                    CustomTimerEntity(
                        MEMBER,
                        "owned",
                        null,
                        SyncState.CREATE_PENDING,
                        run.createdTimer,
                        emptyList(),
                        "create-owned",
                        null,
                        1,
                    ),
                )
            File(context.filesDir, "maestro-request.json").writeText(
                JSONObject()
                    .put("operation", "feature-observe")
                    .put("feature", feature.feature)
                    .put("flow", feature.flow)
                    .put("runId", feature.runId)
                    .put("memberId", MEMBER)
                    .put("parameters", JSONObject(feature.parameters.toString()).put("stage", "timers-local-created"))
                    .toString(),
            )

            coordinator.consumeRequest()

            assertThat(result().getString("status")).isEqualTo("observed")
            assertThat(result().getJSONObject("variables").getString("TIMER_CREATE_LOCAL_ID")).isEqualTo("owned")
            assertPreserved()
            assertThat(current.isAuthorized).isTrue()
            coVerify(exactly = 0) { authManager.refreshAccessToken() }
            coVerify(exactly = 0) { api.getIsRegistered() }
            assertNoFixtureCalls()
        }

    @Test
    fun `관찰 프로토콜은 알 수 없는 키와 숫자형 입력을 파싱 단계에서 거절한다`() {
        for ((key, value) in listOf("extra" to "value", "initialSeconds" to 53, "stage" to 1)) {
            writeObservation()
            val file = File(context.filesDir, "maestro-request.json")
            file.writeText(JSONObject(file.readText()).put(key, value).toString())

            val failure = assertThrows(MaestroSetupFailure::class.java) { protocol.consumeRequest() }

            assertThat(failure.reason).isEqualTo("invalid_request")
            assertPreserved()
        }
    }

    @Test
    fun `offline feature 관찰은 로컬 단계만 받고 서버 단계를 로컬 우회로 허용하지 않는다`() {
        for (stage in MaestroOfflineFixtures.LOCAL_STAGES + MaestroOfflineFixtures.STAGES + "unknown-stage") {
            File(context.filesDir, "maestro-request.json").writeText(
                JSONObject()
                    .put("operation", "feature-observe")
                    .put("feature", "offline")
                    .put("flow", "offline-exercise-create")
                    .put("runId", run.id)
                    .put("memberId", MEMBER)
                    .put("parameters", JSONObject(feature.parameters.toString()).put("stage", stage))
                    .toString(),
            )
            if (stage in MaestroOfflineFixtures.LOCAL_STAGES) {
                assertThat(protocol.consumeRequest()).isInstanceOf(MaestroSetupRequest.FeatureObservation::class.java)
            } else {
                val failure = assertThrows(MaestroSetupFailure::class.java) { protocol.consumeRequest() }
                assertThat(failure.reason).isEqualTo("invalid_request")
            }
        }
        assertPreserved()
    }

    @Test
    fun `운동 서버 ACK 관찰도 실제 인증과 회원 검증이 실패하면 서버 목록을 읽지 않는다`() =
        runTest {
            current = authorizedState()
            val owner = exerciseOwner()
            coEvery { api.getIsRegistered() } returns success(GetIsRegisteredData("other-member", true))
            writeObservation(owner, "exercise-deleted-synced")
            coordinator.consumeRequest()
            assertFailure("member_mismatch")
            assertPreserved()
            coVerify(exactly = 1) { authManager.refreshAccessToken() }
            coVerify(exactly = 1) { api.getIsRegistered() }
            assertNoFixtureCalls()
        }

    @Test
    fun `운동 로컬 관찰 실패는 서버 인증 없이 원 회원과 ownership과 snapshot을 보존한다`() =
        runTest {
            current = authorizedState()
            val owner = exerciseOwner()
            val snapshot = File(context.filesDir, "maestro-offline-state.json").readBytes()
            coEvery { exerciseObserver.observeLocal(MEMBER, any(), any(), "exercise-local-created") } throws
                MaestroSetupFailure("offline_exercise_local_mismatch")
            File(context.filesDir, "maestro-request.json").writeText(
                JSONObject()
                    .put("operation", "feature-observe")
                    .put("feature", owner.feature)
                    .put("flow", owner.flow)
                    .put("runId", owner.runId)
                    .put("memberId", MEMBER)
                    .put("parameters", JSONObject(owner.parameters.toString()).put("stage", "exercise-local-created"))
                    .toString(),
            )
            coordinator.consumeRequest()
            assertFailure("offline_exercise_local_mismatch")
            assertPreserved()
            assertThat(File(context.filesDir, "maestro-offline-state.json").readBytes()).isEqualTo(snapshot)
            coVerify(exactly = 0) { authManager.refreshAccessToken() }
            coVerify(exactly = 0) { api.getIsRegistered() }
            assertNoFixtureCalls()
        }

    @Test
    fun `서버 관찰에서 입력을 바꾸면 원래 snapshot을 유지하고 조회 전에 실패한다`() =
        runTest {
            current = authorizedState()
            writeObservation()
            val file = File(context.filesDir, "maestro-request.json")
            file.writeText(JSONObject(file.readText()).put("updatedSeconds", "97").toString())

            coordinator.consumeRequest()

            assertFailure("offline_snapshot_input_mismatch")
            assertPreserved()
            coVerify(exactly = 0) { authManager.refreshAccessToken() }
            assertNoFixtureCalls()
        }

    @Test
    fun `운동의 여섯 로컬 관찰 단계는 서버 인증 없이 같은 회원과 ownership으로만 진입한다`() =
        runTest {
            val exerciseFeature = feature.copy(flow = "offline-exercise-create")
            protocol.completeFeatureRecovery()
            protocol.markFeatureRecovery(exerciseFeature)
            val snapshotFile = File(context.filesDir, "maestro-offline-state.json")
            snapshotFile.writeText(
                JSONObject(snapshotFile.readText())
                    .put("flow", exerciseFeature.flow)
                    .put("baselineExerciseLocalIds", JSONArray())
                    .toString(),
            )
            current = authorizedState()
            for (stage in MaestroOfflineExerciseFixture.LOCAL_STAGES) {
                File(context.filesDir, "maestro-request.json").writeText(
                    JSONObject()
                        .put("operation", "feature-observe")
                        .put("feature", exerciseFeature.feature)
                        .put("flow", exerciseFeature.flow)
                        .put("runId", exerciseFeature.runId)
                        .put("memberId", MEMBER)
                        .put("parameters", JSONObject(exerciseFeature.parameters.toString()).put("stage", stage))
                        .toString(),
                )

                coordinator.consumeRequest()

                assertThat(result().getString("status")).isEqualTo("observed")
                coVerify(exactly = 1) { exerciseObserver.observeLocal(MEMBER, run, any(), stage) }
            }
            assertThat(preferences.getMemberId()).isEqualTo(MEMBER)
            assertThat(pending).hasSize(3)
            assertThat(recoveryFile.exists()).isTrue()
            coVerify(exactly = 0) { authManager.refreshAccessToken() }
            coVerify(exactly = 0) { api.getIsRegistered() }
            coVerify(exactly = 0) { dataCleaner.clearAll() }
        }

    @Test
    fun `정리 안전성 실패는 서버 삭제와 공통 정리 전에 복구 파일과 pending을 보존한다`() =
        runTest {
            coEvery { exerciseObserver.requireSafeCleanup(MEMBER, run, any()) } throws
                MaestroSetupFailure("offline_exercise_cleanup_unsafe")
            writeCleanup()

            coordinator.consumeRequest()

            assertFailure("offline_exercise_cleanup_unsafe")
            assertPreserved()
            coVerify(exactly = 0) { api.deleteExerciseRecord(any()) }
            coVerify(exactly = 0) { api.deleteCustomTimer(any(), any()) }
            coVerify(exactly = 0) { commonCleaner.clean(any(), any()) }
        }

    @Test
    fun `서버 관찰 단계는 로컬 전용 경로로 사용할 수 없다`() {
        File(context.filesDir, "maestro-request.json").writeText(
            JSONObject()
                .put("operation", "feature-observe")
                .put("feature", feature.feature)
                .put("flow", "offline-exercise-create")
                .put("runId", feature.runId)
                .put("memberId", MEMBER)
                .put("parameters", JSONObject(feature.parameters.toString()).put("stage", "exercise-created-synced"))
                .toString(),
        )

        val failure = assertThrows(MaestroSetupFailure::class.java) { protocol.consumeRequest() }

        assertThat(failure.reason).isEqualTo("invalid_request")
        assertPreserved()
    }

    @Test
    fun `일반 인증은 같은 회원의 식별자와 미전송 데이터를 보존한다`() =
        runTest {
            val memberId = bootstrap.authenticate(savedState, MEMBER)

            assertThat(memberId).isEqualTo(MEMBER)
            assertThat(preferences.getMemberId()).isEqualTo(MEMBER)
            assertThat(preferences.getRetainedMemberId()).isEqualTo(MEMBER)
            assertThat(preferences.getMemberSubject()).isEqualTo(SUBJECT)
            assertThat(preferences.getPendingLogin()).isNull()
            assertThat(pending).containsExactly("pending-create", "pending-update", "pending-delete")
            coVerify(exactly = 0) { dataCleaner.clearAll() }
            coVerify(exactly = 0) { dataCleaner.clearForAccountAdoption(any(), any(), any()) }
            coVerify(exactly = 1) { authManager.refreshAccessToken() }
            coVerify(exactly = 1) { api.getIsRegistered() }
        }

    @Test
    fun `일반 인증은 다른 회원의 계정 교체를 승인하지 않고 미전송 데이터를 보존한다`() {
        preferences.saveMemberId("other-local-member", null)

        val failure =
            assertThrows(MaestroSetupFailure::class.java) {
                runTest { bootstrap.authenticate(savedState, MEMBER) }
            }

        assertThat(failure.reason).isEqualTo("registration_confirmation_required")
        assertThat(preferences.getRetainedMemberId()).isEqualTo("other-local-member")
        assertThat(preferences.getMemberId()).isNull()
        assertThat(preferences.getPendingLogin()?.targetMemberId).isEqualTo(MEMBER)
        assertThat(preferences.getPendingLogin()?.confirmationId).isNotNull()
        assertThat(pending).containsExactly("pending-create", "pending-update", "pending-delete")
        coVerify(exactly = 0) { dataCleaner.clearAll() }
        coVerify(exactly = 0) { dataCleaner.clearForAccountAdoption(any(), any(), any()) }
        coVerify(exactly = 1) { authManager.refreshAccessToken() }
        coVerify(exactly = 1) { api.getIsRegistered() }
    }

    @Test
    fun `실제 등록 HTTP 실패는 private 결과로 전달되고 fixture 준비나 정리를 시작하지 않는다`() =
        runTest {
            val fixture = mockk<MaestroFeatureFixture>()
            val coordinator = MaestroSetupCoordinator(protocol, bootstrap, commonCleaner, mapOf("offline" to fixture), offline)
            val secret = "SYNTHETIC_SECRET token/member/body/message/https://private.example.test"
            coEvery { api.getIsRegistered() } throws HttpException(Response.error<Unit>(502, secret.toResponseBody()))
            writeCleanup()
            val requestFile = File(context.filesDir, "maestro-request.json")
            requestFile.writeText(JSONObject(requestFile.readText()).put("operation", "prepare").toString())

            coordinator.consumeRequest()

            assertFailure("registration_http_502")
            assertThat(resultFile.readText()).doesNotContain(secret)
            assertThat(resultFile.readText()).doesNotContain(MEMBER)
            assertThat(result().keys().asSequence().toSet()).containsExactly("status", "reason", "cleanupFailures")
            assertThat(result().getJSONArray("cleanupFailures").length()).isEqualTo(0)
            coVerify(exactly = 1) { api.getIsRegistered() }
            coVerify(exactly = 0) { fixture.prepare(any()) }
            coVerify(exactly = 0) { fixture.cleanup(any()) }
            coVerify(exactly = 0) { dataCleaner.clearAll() }
            assertNoFixtureCalls()
        }

    @Test
    fun `offline control은 로그인 동작에만 엄격한 자격 증명 쌍을 받는다`() {
        val owner = feature.copy(flow = "offline-session-adoption")
        val invalid =
            listOf<(JSONObject) -> Unit>(
                { it.put("extra", "value") },
                { it.put("action", "unknown-action") },
                { it.put("action", 1) },
                { it.put("authState", savedState.jsonSerialize()) },
                { it.put("targetMemberId", "peer") },
                { it.put("action", "stage-peer-login") },
                { it.put("action", "stage-peer-login").put("authState", savedState.jsonSerialize()) },
                { it.put("action", "stage-peer-login").put("targetMemberId", "peer") },
                {
                    it.put("action", "stage-peer-login").put("authState", savedState.jsonSerialize())
                        .put("targetMemberId", MEMBER)
                },
                {
                    it.put("action", "stage-primary-login").put("authState", savedState.jsonSerialize())
                        .put("targetMemberId", "peer")
                },
                { it.getJSONObject("parameters").put("stage", "session-pending") },
            )
        val file = File(context.filesDir, "maestro-request.json")
        for (change in invalid) {
            val json = controlRequest(owner, "force-exit")
            change(json)
            file.writeText(json.toString())
            val failure = assertThrows(MaestroSetupFailure::class.java) { protocol.consumeRequest() }
            assertThat(failure.reason).isEqualTo("invalid_request")
            assertThat(file.exists()).isFalse()
            assertPreserved()
        }
        file.writeText(
            controlRequest(owner, "stage-peer-login")
                .put("authState", savedState.jsonSerialize()).put("targetMemberId", "peer").toString(),
        )
        val request = protocol.consumeRequest() as MaestroSetupRequest.OfflineControl
        assertThat(request.action).isEqualTo("stage-peer-login")
        assertThat(request.targetMemberId).isEqualTo("peer")
        assertThat(request.preserveLocalDataOnFailure).isTrue()
        assertThat(request.preserveSessionOnFailure).isTrue()
    }

    @Test
    fun `해석 불가 입력과 알 수 없는 operation은 로그인 대기와 원본을 변경하지 않는다`() =
        runTest {
            current = authorizedState()
            loginSession.beginLogin()
            val boundary = preferences.getPendingLogin()
            val snapshot = File(context.filesDir, "maestro-offline-state.json").readBytes()
            for (text in listOf("{", JSONObject().put("operation", "unknown-operation").toString())) {
                File(context.filesDir, "maestro-request.json").writeText(text)

                coordinator.consumeRequest()

                assertFailure("invalid_request")
                assertThat(preferences.getPendingLogin()).isEqualTo(boundary)
                assertThat(preferences.getRetainedMemberId()).isEqualTo(MEMBER)
                assertThat(preferences.getMemberId()).isNull()
                assertThat(File(context.filesDir, "maestro-offline-state.json").readBytes()).isEqualTo(snapshot)
                assertThat(pending).containsExactly("pending-create", "pending-update", "pending-delete")
            }
            assertNoFixtureCalls()
            coVerify(exactly = 0) { dataCleaner.clearAll() }
        }

    @Test
    fun `세션 제어 실패는 pending 로그인과 retained 회원과 private ownership을 보존한다`() =
        runTest {
            val owner = extendedOwner("offline-session-adoption")
            current = authorizedState()
            loginSession.beginLogin()
            val boundary = preferences.getPendingLogin()
            val snapshot = File(context.filesDir, "maestro-offline-state.json").readBytes()
            coEvery { sessionCases.control(any(), any(), any(), "stage-peer-login", any(), "peer") } throws
                MaestroSetupFailure("offline_session_boundary_invalid")
            File(context.filesDir, "maestro-request.json").writeText(
                controlRequest(owner, "stage-peer-login")
                    .put("authState", savedState.jsonSerialize()).put("targetMemberId", "peer").toString(),
            )

            coordinator.consumeRequest()

            assertFailure("offline_session_boundary_invalid")
            assertThat(preferences.getPendingLogin()).isEqualTo(boundary)
            assertThat(preferences.getRetainedMemberId()).isEqualTo(MEMBER)
            assertThat(File(context.filesDir, "maestro-offline-state.json").readBytes()).isEqualTo(snapshot)
            assertThat(recoveryFile.readBytes()).isEqualTo(recoveryBytes)
            assertThat(pending).containsExactly("pending-create", "pending-update", "pending-delete")
            coVerify(exactly = 0) { authManager.refreshAccessToken() }
            coVerify(exactly = 0) { dataCleaner.clearAll() }
            assertNoFixtureCalls()
        }

    @Test
    fun `foreign control은 인증이나 helper 전에 private 소유권에서 실패한다`() =
        runTest {
            val owner = extendedOwner("offline-body-retry")
            current = authorizedState()
            val before = current.jsonSerializeString()
            val snapshot = File(context.filesDir, "maestro-offline-state.json").readBytes()
            File(context.filesDir, "maestro-request.json").writeText(
                controlRequest(owner.copy(memberId = "foreign"), "block-body").toString(),
            )

            coordinator.consumeRequest()

            assertFailure("feature_recovery_owner_mismatch")
            assertThat(current.jsonSerializeString()).isEqualTo(before)
            assertThat(File(context.filesDir, "maestro-offline-state.json").readBytes()).isEqualTo(snapshot)
            assertPreserved()
            coVerify(exactly = 0) { exerciseCases.control(any(), any(), any(), any()) }
            coVerify(exactly = 0) { authManager.refreshAccessToken() }
            assertNoFixtureCalls()
        }

    @Test
    fun `로컬 control은 서버 인증 없이 동작하고 helper 증거를 저장한 뒤 controlled를 반환한다`() =
        runTest {
            val owner = extendedOwner("offline-body-retry")
            current = authorizedState()
            coEvery { exerciseCases.control(any(), run, any(), "block-body") } answers {
                thirdArg<JSONObject>().put("extendedExercise", JSONObject().put("firstAttempt", "frozen-request"))
                emptyMap()
            }
            File(context.filesDir, "maestro-request.json").writeText(controlRequest(owner, "block-body").toString())

            coordinator.consumeRequest()

            assertThat(result().getString("status")).isEqualTo("controlled")
            val snapshot = JSONObject(File(context.filesDir, "maestro-offline-state.json").readText())
            assertThat(snapshot.getJSONObject("extendedExercise").getString("firstAttempt")).isEqualTo("frozen-request")
            assertPreserved()
            coVerify(exactly = 0) { authManager.refreshAccessToken() }
            coVerify(exactly = 0) { api.getIsRegistered() }
            verify(exactly = 0) { stateManager.update(any<AuthorizationResponse>(), any()) }
        }

    @Test
    fun `서버 변경 control은 실제 등록 회원 불일치 시 helper를 실행하지 않는다`() =
        runTest {
            val owner = extendedOwner("offline-conflict-server")
            current = authorizedState()
            coEvery { api.getIsRegistered() } returns success(GetIsRegisteredData("foreign", true))
            File(context.filesDir, "maestro-request.json").writeText(controlRequest(owner, "remote-update").toString())

            coordinator.consumeRequest()

            assertFailure("member_mismatch")
            assertPreserved()
            coVerify(exactly = 1) { authManager.refreshAccessToken() }
            coVerify(exactly = 1) { api.getIsRegistered() }
            coVerify(exactly = 0) { exerciseCases.control(any(), any(), any(), any()) }
            assertNoFixtureCalls()
        }

    @Test
    fun `세션 정리는 저장된 자격 증명으로 승인 대기 경계를 우회하지 않는다`() =
        runTest {
            val owner = extendedOwner("offline-session-adoption")
            current = authorizedState()
            loginSession.beginLogin()
            val boundary = preferences.getPendingLogin()
            val snapshot = File(context.filesDir, "maestro-offline-state.json").readBytes()
            coEvery { sessionCases.requireSafeCleanup(any(), any(), any()) } throws
                MaestroSetupFailure("offline_session_cleanup_unsafe")
            writeCleanup(owner)

            coordinator.consumeRequest()

            assertFailure("offline_session_cleanup_unsafe")
            assertThat(preferences.getPendingLogin()).isEqualTo(boundary)
            assertThat(preferences.getRetainedMemberId()).isEqualTo(MEMBER)
            assertThat(File(context.filesDir, "maestro-offline-state.json").readBytes()).isEqualTo(snapshot)
            assertThat(recoveryFile.readBytes()).isEqualTo(recoveryBytes)
            coVerify(exactly = 0) { authManager.refreshAccessToken() }
            coVerify(exactly = 0) { exerciseCases.cleanup(any(), any(), any()) }
            verify(exactly = 0) { stateManager.update(any<AuthorizationResponse>(), any()) }
            verify(exactly = 0) { stateManager.update(any<TokenResponse>(), any()) }
            assertNoFixtureCalls()
        }

    private fun extendedOwner(flow: String): MaestroFeatureRequest {
        val owner = feature.copy(flow = flow)
        protocol.completeFeatureRecovery()
        protocol.markFeatureRecovery(owner)
        recoveryBytes = recoveryFile.readBytes()
        val file = File(context.filesDir, "maestro-offline-state.json")
        file.writeText(JSONObject(file.readText()).put("flow", flow).toString())
        return owner
    }

    private fun controlRequest(
        owner: MaestroFeatureRequest,
        action: String,
    ): JSONObject =
        JSONObject()
            .put("operation", "offline-control")
            .put("memberId", owner.memberId)
            .put("feature", owner.feature)
            .put("flow", owner.flow)
            .put("runId", owner.runId)
            .put("parameters", JSONObject(owner.parameters.toString()))
            .put("action", action)

    private fun exerciseOwner(): MaestroFeatureRequest {
        val owner = feature.copy(flow = "offline-exercise-create")
        protocol.completeFeatureRecovery()
        protocol.markFeatureRecovery(owner)
        recoveryBytes = recoveryFile.readBytes()
        val file = File(context.filesDir, "maestro-offline-state.json")
        file.writeText(JSONObject(file.readText()).put("flow", owner.flow).put("baselineExerciseLocalIds", JSONArray()).toString())
        return owner
    }

    private fun authorizedState(client: String = CLIENT): AuthState {
        val request =
            AuthorizationRequest.Builder(trusted, client, ResponseTypeValues.CODE, Uri.parse(config.redirectUri))
                .setScope("openid")
                .build()
        val response = AuthorizationResponse.Builder(request).setAuthorizationCode("test-code").build()
        return AuthState().apply {
            update(response, null)
            update(tokens(response, "saved-refresh-token"), null)
        }
    }

    private fun tokens(
        response: AuthorizationResponse,
        refreshToken: String?,
        idToken: String? = jwt(),
    ): TokenResponse =
        TokenResponse.Builder(response.createTokenExchangeRequest())
            .setTokenType("Bearer")
            .setAccessToken("test-access-token")
            .setIdToken(idToken)
            .setRefreshToken(refreshToken)
            .build()

    private fun jwt(): String {
        val payload = JSONObject().put("sub", SUBJECT).put("iss", ISSUER).put("aud", CLIENT)
        return "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9." +
            Base64.encodeToString(payload.toString().toByteArray(), Base64.NO_WRAP or Base64.NO_PADDING or Base64.URL_SAFE) +
            ".synthetic-signature"
    }

    private fun writeCleanup(
        owner: MaestroFeatureRequest = feature,
        state: AuthState = savedState,
    ) {
        File(context.filesDir, "maestro-request.json").writeText(
            JSONObject()
                .put("operation", "cleanup")
                .put("authState", state.jsonSerialize())
                .put("memberId", owner.memberId)
                .put("fixtureStartDate", LocalDate.of(2026, 1, 1).toString())
                .put("feature", owner.feature)
                .put("flow", owner.flow)
                .put("runId", owner.runId)
                .put("parameters", owner.parameters)
                .toString(),
        )
    }

    private fun writeObservation(
        owner: MaestroFeatureRequest = feature,
        stage: String = "timers-synced",
    ) {
        File(context.filesDir, "maestro-request.json").writeText(
            JSONObject()
                .put("operation", "offline-observe")
                .put("memberId", MEMBER)
                .put("runId", run.id)
                .put("flow", owner.flow)
                .put("startedAt", run.startedAt.toString())
                .put("endedAt", run.endedAt.toString())
                .put("initialSeconds", "45")
                .put("updatedSeconds", "75")
                .put("stepName", "offline-step")
                .put("stage", stage)
                .toString(),
        )
    }

    private fun assertFailure(reason: String) {
        val result = result()
        assertThat(result.getString("status")).isEqualTo("failed")
        assertThat(result.getString("reason")).isEqualTo(reason)
    }

    private fun assertPreserved(member: String = MEMBER) {
        assertThat(preferences.getMemberId()).isEqualTo(member)
        assertThat(pending).containsExactly("pending-create", "pending-update", "pending-delete")
        assertThat(recoveryFile.readBytes()).isEqualTo(recoveryBytes)
        coVerify(exactly = 0) { dataCleaner.clearAll() }
    }

    private fun assertNoFixtureCalls() {
        coVerify(exactly = 0) { api.getExerciseList(any()) }
        coVerify(exactly = 0) { api.getCustomTimerList() }
        coVerify(exactly = 0) { api.deleteExerciseRecord(any()) }
        coVerify(exactly = 0) { api.deleteCustomTimer(any(), any()) }
        coVerify(exactly = 0) { commonCleaner.clean(any(), any()) }
    }

    private fun result(): JSONObject = JSONObject(resultFile.readText())

    private fun <T> success(data: T): BaseResponse<T> = BaseResponse(true, "OK", "", data)

    private companion object {
        const val MEMBER = "dedicated-member"
        const val SUBJECT = "dedicated-subject"
        const val CLIENT = "test-client"
        const val ISSUER = "https://dev-auth.example.test/pool"
    }
}
