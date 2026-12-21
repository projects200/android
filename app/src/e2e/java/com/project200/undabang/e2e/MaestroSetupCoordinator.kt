package com.project200.undabang.e2e

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class MaestroSetupCoordinator
    @Inject
    constructor(
        private val protocol: MaestroSetupProtocol,
        private val sessionBootstrap: MaestroSessionBootstrap,
        private val fixtureCleaner: MaestroFixtureCleaner,
        private val featureFixtures: Map<String, @JvmSuppressWildcards MaestroFeatureFixture>,
        private val offlineFixtures: MaestroOfflineFixtures,
    ) {
        private val requestMutex = Mutex()

        suspend fun consumeRequest() =
            // Activity 종료로 refresh 콜백과 실패 정리가 교차하지 않도록 작업을 끝까지 직렬화합니다
            withContext(NonCancellable + Dispatchers.IO) {
                requestMutex.withLock {
                    // 분류되지 않은 입력은 보존 중인 계정·로그인 경계도 변경하지 않습니다.
                    var preserveLocalDataOnFailure = true
                    var preserveSessionOnFailure = true
                    try {
                        val request = protocol.consumeRequest()
                        preserveLocalDataOnFailure = request.preserveLocalDataOnFailure
                        preserveSessionOnFailure = request.preserveSessionOnFailure
                        protocol.clearOutputs()
                        when (request) {
                            MaestroSetupRequest.Export -> {
                                val memberId = sessionBootstrap.authenticate(sessionBootstrap.currentState())
                                protocol.writeSession(sessionBootstrap.currentState(), memberId)
                                protocol.writeStatus("exported")
                            }
                            is MaestroSetupRequest.FixtureOperation -> runFixtureOperation(request)
                            is MaestroSetupRequest.OfflineObservation -> {
                                protocol.validateFeatureRecovery(request.featureRequest, required = true)
                                offlineFixtures.validateRequest(request.featureRequest)
                                offlineFixtures.validateDate(request.run)
                                if (!MaestroOfflineFixtures.isSessionStage(request.featureRequest, request.stage)) {
                                    sessionBootstrap.verifyCurrent(request.memberId)
                                }
                                val variables = offlineFixtures.observeServer(request.featureRequest, request.stage)
                                protocol.writeStatus("observed", variables)
                            }
                            is MaestroSetupRequest.OfflineControl -> {
                                val feature = request.featureRequest
                                protocol.validateFeatureRecovery(feature, required = true)
                                offlineFixtures.validateRequest(feature)
                                offlineFixtures.validateDate(MaestroOfflineFixtures.run(feature))
                                if (request.action !in MaestroOfflineSessionCases.CONTROL_ACTIONS) {
                                    if (request.action == "remote-update" || request.action == "remote-delete") {
                                        sessionBootstrap.verifyCurrent(feature.memberId)
                                    } else {
                                        sessionBootstrap.verifyLocalCurrent(feature.memberId)
                                    }
                                }
                                val variables =
                                    offlineFixtures.control(feature, request.action, request.authState, request.targetMemberId)
                                protocol.writeStatus("controlled", variables)
                            }
                            is MaestroSetupRequest.FeatureObservation -> {
                                protocol.validateFeatureRecovery(request.featureRequest, required = true)
                                if (request.featureRequest.feature == "offline") {
                                    offlineFixtures.validateRequest(request.featureRequest)
                                    if (!MaestroOfflineFixtures.isSessionStage(request.featureRequest, request.stage)) {
                                        // 기존 로컬 단계는 계속 현재 인증 회원만 허용합니다.
                                        sessionBootstrap.verifyLocalCurrent(request.memberId)
                                    }
                                } else {
                                    sessionBootstrap.verifyCurrent(request.memberId)
                                }
                                val handler =
                                    featureFixtures[request.featureRequest.feature]
                                        ?: throw MaestroSetupFailure("feature_fixture_missing")
                                val variables = handler.observe(request.featureRequest, request.stage)
                                protocol.writeStatus("observed", variables)
                            }
                        }
                    } catch (failure: MaestroSetupFailure) {
                        failClosed(failure.reason, preserveLocalDataOnFailure, preserveSessionOnFailure)
                    } catch (_: Exception) {
                        // 예외 본문이나 서버 응답을 결과 파일과 로그로 전달하지 않습니다
                        failClosed("setup_failed", preserveLocalDataOnFailure, preserveSessionOnFailure)
                    }
                }
            }

        private suspend fun runFixtureOperation(request: MaestroSetupRequest.FixtureOperation) {
            val today = LocalDate.now()
            if (request.fixtureStartDate > today) throw MaestroSetupFailure("fixture_range_invalid")
            val feature = request.featureRequest
            val offlineCleanup = request.operation == "cleanup" && feature?.feature == "offline"
            if (offlineCleanup) {
                val owned = feature ?: throw MaestroSetupFailure("invalid_request")
                fixtureStep("setup_recovery_failed") {
                    protocol.validateFeatureRecovery(owned, required = true)
                    offlineFixtures.validateRequest(owned)
                }
                if (MaestroOfflineFixtures.isExtendedRequest(owned)) {
                    fixtureStep("setup_recovery_failed") { offlineFixtures.validateCleanupContext(owned) }
                    fixtureStep("setup_session_failed") { sessionBootstrap.verifyCurrent(request.memberId) }
                } else {
                    fixtureStep("setup_session_failed") {
                        sessionBootstrap.authenticateForOfflineCleanup(request.authState, request.memberId)
                    }
                }
            } else {
                val extended = feature?.let { MaestroOfflineFixtures.isExtendedRequest(it) } == true
                if (extended) fixtureStep("setup_recovery_failed") { protocol.validateFeatureRecovery(feature) }
                fixtureStep("setup_session_failed") { sessionBootstrap.authenticate(request.authState, request.memberId) }
                if (!extended) fixtureStep("setup_recovery_failed") { protocol.validateFeatureRecovery(feature) }
            }
            // 인증과 대상 handler 확인을 모두 마친 뒤에만 서버 정리를 시작합니다.
            val handler =
                feature?.let {
                    featureFixtures[it.feature] ?: throw MaestroSetupFailure("feature_fixture_missing")
                }
            val variables =
                if (request.operation == "prepare") {
                    fixtureStep("setup_fixture_clean_failed") { fixtureCleaner.clean(request.fixtureStartDate, today) }
                    if (feature != null && handler != null) {
                        fixtureStep("setup_recovery_failed") { protocol.markFeatureRecovery(feature) }
                        fixtureStep("setup_feature_prepare_failed") { handler.prepare(feature) }
                    } else {
                        emptyMap()
                    }
                } else {
                    if (feature != null && handler != null) {
                        fixtureStep("setup_feature_cleanup_failed") { handler.cleanup(feature) }
                    }
                    if (feature == null || !MaestroOfflineFixtures.isExtendedRequest(feature)) {
                        fixtureStep("setup_fixture_clean_failed") { fixtureCleaner.clean(request.fixtureStartDate, today) }
                    }
                    fixtureStep("setup_session_failed") { sessionBootstrap.clearSession() }
                    if (feature != null) fixtureStep("setup_recovery_failed") { protocol.completeFeatureRecovery() }
                    emptyMap()
                }
            fixtureStep("setup_result_failed") {
                protocol.writeStatus(if (request.operation == "prepare") "ready" else "cleaned", variables)
            }
        }

        private inline fun <T> fixtureStep(
            reason: String,
            block: () -> T,
        ): T =
            try {
                block()
            } catch (failure: MaestroSetupFailure) {
                throw failure
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                throw MaestroSetupFailure(reason)
            }

        private suspend fun failClosed(
            reason: String,
            preserveLocalDataOnFailure: Boolean,
            preserveSessionOnFailure: Boolean,
        ) {
            val cleanupFailures = mutableListOf<String>()
            try {
                protocol.deleteRequest()
            } catch (_: Exception) {
                cleanupFailures += "private_file_failed"
            }
            try {
                if (!preserveSessionOnFailure) {
                    if (preserveLocalDataOnFailure) {
                        sessionBootstrap.clearTokens()
                    } else {
                        sessionBootstrap.clearSession()
                    }
                }
            } catch (_: Exception) {
                cleanupFailures += "local_session_clear_failed"
            }
            try {
                protocol.deleteSession()
            } catch (_: Exception) {
                if ("private_file_failed" !in cleanupFailures) {
                    cleanupFailures += "private_file_failed"
                }
            }
            try {
                protocol.writeFailure(reason, cleanupFailures)
            } catch (_: Exception) {
                // 결과를 쓸 수 없으면 이전 성공 파일도 지워 호스트가 성공으로 해석하지 못하게 합니다
                try {
                    protocol.clearOutputs()
                } catch (_: Exception) {
                    // 호스트는 결과 파일 부재 또는 private 파일 I/O 실패를 테스트 실패로 처리합니다
                }
            }
        }
    }
