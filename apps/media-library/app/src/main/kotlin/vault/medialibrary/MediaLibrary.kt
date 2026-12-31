package vault.medialibrary

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.google.auth.oauth2.GoogleCredentials
import com.google.common.cache.CacheBuilder
import com.google.common.util.concurrent.Striped
import com.google.crypto.tink.Aead
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.TinkJsonProtoKeysetFormat
import com.google.crypto.tink.aead.AeadConfig
import com.google.genai.Client
import com.google.genai.errors.ApiException
import com.google.genai.errors.GenAiIOException
import com.google.genai.types.ClientOptions
import com.google.genai.types.GenerateContentResponseUsageMetadata
import com.google.genai.types.HttpOptions
import com.google.genai.types.HttpRetryOptions
import com.google.protobuf.ByteString
import com.google.protobuf.Timestamp
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import com.nimbusds.oauth2.sdk.AccessTokenResponse
import com.nimbusds.oauth2.sdk.RefreshTokenGrant
import com.nimbusds.oauth2.sdk.Scope
import com.nimbusds.oauth2.sdk.TokenRequest
import com.nimbusds.oauth2.sdk.TokenResponse
import com.nimbusds.oauth2.sdk.TokenRevocationRequest
import com.nimbusds.oauth2.sdk.`as`.AuthorizationServerMetadata
import com.nimbusds.oauth2.sdk.device.DeviceAuthorizationGrantError
import com.nimbusds.oauth2.sdk.device.DeviceAuthorizationRequest
import com.nimbusds.oauth2.sdk.device.DeviceAuthorizationResponse
import com.nimbusds.oauth2.sdk.device.DeviceCodeGrant
import com.nimbusds.oauth2.sdk.http.HTTPRequest
import com.nimbusds.oauth2.sdk.id.ClientID
import com.nimbusds.oauth2.sdk.id.Issuer
import com.nimbusds.oauth2.sdk.token.RefreshToken
import com.openai.errors.OpenAIIoException
import com.openai.errors.OpenAIServiceException
import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.oshai.kotlinlogging.withLoggingContext
import io.github.resilience4j.micrometer.tagged.TaggedRateLimiterMetrics
import io.github.resilience4j.ratelimiter.RateLimiter
import io.github.resilience4j.ratelimiter.RateLimiterConfig
import io.github.resilience4j.ratelimiter.RateLimiterRegistry
import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import io.micrometer.observation.ObservationRegistry
import io.swagger.v3.oas.annotations.Hidden
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.headers.Header
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.DiscriminatorMapping
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.media.IntegerSchema
import io.swagger.v3.oas.models.media.ObjectSchema
import io.swagger.v3.oas.models.media.StringSchema
import io.temporal.activity.Activity
import io.temporal.activity.ActivityCancellationType
import io.temporal.activity.ActivityExecutionContext
import io.temporal.activity.ActivityInfo
import io.temporal.activity.ActivityInterface
import io.temporal.activity.ActivityOptions
import io.temporal.api.common.v1.Memo
import io.temporal.api.enums.v1.ParentClosePolicy
import io.temporal.api.enums.v1.ScheduleOverlapPolicy
import io.temporal.api.enums.v1.WorkflowExecutionStatus
import io.temporal.api.enums.v1.WorkflowIdReusePolicy
import io.temporal.api.errordetails.v1.NamespaceNotFoundFailure
import io.temporal.api.workflow.v1.WorkflowExecutionInfo
import io.temporal.api.workflowservice.v1.ListWorkflowExecutionsRequest
import io.temporal.client.ActivityCompletionException
import io.temporal.client.WorkflowClient
import io.temporal.client.WorkflowClientOptions
import io.temporal.client.WorkflowNotFoundException
import io.temporal.client.WorkflowOptions
import io.temporal.client.WorkflowServiceException
import io.temporal.client.WorkflowStub
import io.temporal.client.WorkflowTargetOptions
import io.temporal.client.schedules.Schedule
import io.temporal.client.schedules.ScheduleActionStartWorkflow
import io.temporal.client.schedules.ScheduleAlreadyRunningException
import io.temporal.client.schedules.ScheduleClient
import io.temporal.client.schedules.ScheduleIntervalSpec
import io.temporal.client.schedules.ScheduleOptions
import io.temporal.client.schedules.SchedulePolicy
import io.temporal.client.schedules.ScheduleSpec
import io.temporal.client.schedules.ScheduleUpdate
import io.temporal.common.RetryOptions
import io.temporal.common.VersioningBehavior
import io.temporal.common.WorkerDeploymentVersion
import io.temporal.common.interceptors.ActivityInboundCallsInterceptor
import io.temporal.common.interceptors.ActivityInboundCallsInterceptorBase
import io.temporal.common.interceptors.WorkerInterceptorBase
import io.temporal.failure.ActivityFailure
import io.temporal.failure.ApplicationFailure
import io.temporal.failure.CanceledFailure
import io.temporal.serviceclient.StatusUtils
import io.temporal.spring.boot.TemporalOptionsCustomizer
import io.temporal.worker.WorkerDeploymentOptions
import io.temporal.worker.WorkerOptions
import io.temporal.workflow.Async
import io.temporal.workflow.ChildWorkflowCancellationType
import io.temporal.workflow.ChildWorkflowOptions
import io.temporal.workflow.Promise
import io.temporal.workflow.SignalMethod
import io.temporal.workflow.Workflow
import io.temporal.workflow.WorkflowInterface
import io.temporal.workflow.WorkflowMethod
import jakarta.servlet.DispatcherType
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.validation.Valid
import jakarta.validation.Validator
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.PositiveOrZero
import jakarta.validation.constraints.Size
import okhttp3.OkHttpClient
import org.hibernate.validator.constraints.time.DurationMin
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.JSONB
import org.jooq.Record
import org.jooq.impl.DSL
import org.jooq.impl.DSL.currentOffsetDateTime
import org.jooq.impl.DSL.excluded
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.inline
import org.jooq.impl.DSL.lower
import org.jooq.impl.DSL.row
import org.jooq.impl.DSL.trueCondition
import org.jooq.impl.DSL.value
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springdoc.core.customizers.OpenApiCustomizer
import org.springframework.ai.chat.client.ChatClient
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor
import org.springframework.ai.chat.metadata.FinishReasonCategory
import org.springframework.ai.chat.metadata.Usage
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.chat.model.ToolContext
import org.springframework.ai.google.genai.metadata.GoogleGenAiUsage
import org.springframework.ai.model.google.genai.autoconfigure.chat.GoogleGenAiChatProperties
import org.springframework.ai.model.google.genai.autoconfigure.chat.GoogleGenAiConnectionProperties
import org.springframework.ai.model.openai.autoconfigure.OpenAiAutoConfigurationUtil.resolveCommonProperties
import org.springframework.ai.model.openai.autoconfigure.OpenAiCommonProperties
import org.springframework.ai.model.openai.autoconfigure.OpenAiResponsesChatProperties
import org.springframework.ai.model.tool.DefaultToolCallingManager
import org.springframework.ai.model.tool.ToolCallLimitExceededException
import org.springframework.ai.openai.responses.OpenAiResponsesException
import org.springframework.ai.openai.responses.OpenAiResponsesMetadata
import org.springframework.ai.retry.TransientAiException
import org.springframework.ai.support.ToolCallbacks
import org.springframework.ai.tool.ToolCallback
import org.springframework.ai.tool.annotation.Tool
import org.springframework.ai.tool.annotation.ToolParam
import org.springframework.ai.tool.execution.ToolExecutionException
import org.springframework.beans.factory.InitializingBean
import org.springframework.beans.factory.SmartInitializingSingleton
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer
import org.springframework.boot.diagnostics.FailureAnalysis
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder
import org.springframework.boot.http.client.HttpRedirects
import org.springframework.boot.http.client.autoconfigure.HttpClientsProperties
import org.springframework.boot.http.client.autoconfigure.service.HttpServiceClientProperties
import org.springframework.boot.runApplication
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.ApplicationListener
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Lazy
import org.springframework.context.event.EventListener
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.core.io.ClassPathResource
import org.springframework.core.io.Resource
import org.springframework.core.task.AsyncTaskExecutor
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.DuplicateKeyException
import org.springframework.dao.TransientDataAccessException
import org.springframework.dao.TransientDataAccessResourceException
import org.springframework.http.CacheControl
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpRequest
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED
import org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON_VALUE
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.http.client.ClientHttpRequestExecution
import org.springframework.http.client.ClientHttpRequestInterceptor
import org.springframework.http.client.ClientHttpResponse
import org.springframework.http.client.support.HttpRequestWrapper
import org.springframework.scheduling.TaskScheduler
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.event.InteractiveAuthenticationSuccessEvent
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser
import org.springframework.security.oauth2.core.oidc.user.OidcUser
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.AccessDeniedHandler
import org.springframework.security.web.authentication.HttpStatusEntryPoint
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler
import org.springframework.security.web.csrf.CsrfException
import org.springframework.security.web.csrf.CsrfToken
import org.springframework.security.web.savedrequest.NullRequestCache
import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.util.LinkedMultiValueMap
import org.springframework.util.MultiValueMap
import org.springframework.validation.annotation.Validated
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestMethod
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import org.springframework.web.client.body
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.server.ResponseStatusException
import org.springframework.web.service.annotation.GetExchange
import org.springframework.web.service.annotation.PostExchange
import org.springframework.web.service.registry.ImportHttpServices
import org.springframework.web.util.UriComponentsBuilder
import org.springframework.web.util.UriUtils
import reactor.netty.http.client.HttpClient
import reactor.netty.resources.ConnectionProvider
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.DeviceAuthorizationState.Approved
import vault.medialibrary.DeviceAuthorizationState.Authorized
import vault.medialibrary.DeviceAuthorizationState.AwaitingApproval
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.jooq.tables.records.AccountAuthorizationRecord
import vault.medialibrary.jooq.tables.records.InventoryEntryRecord
import vault.medialibrary.jooq.tables.records.InventorySyncRecord
import vault.medialibrary.jooq.tables.records.LinkedAccountRecord
import vault.medialibrary.jooq.tables.references.ACCOUNT_AUTHORIZATION
import vault.medialibrary.jooq.tables.references.APP_USER
import vault.medialibrary.jooq.tables.references.ENTRY_IDENTIFICATION
import vault.medialibrary.jooq.tables.references.IDENTIFICATION_LEASE
import vault.medialibrary.jooq.tables.references.IDENTIFICATION_OBSERVATION
import vault.medialibrary.jooq.tables.references.INVENTORY_ENTRY
import vault.medialibrary.jooq.tables.references.INVENTORY_SCAN_ITEM
import vault.medialibrary.jooq.tables.references.INVENTORY_SYNC
import vault.medialibrary.jooq.tables.references.LINKED_ACCOUNT
import vault.medialibrary.jooq.tables.references.LOGIN_IDENTITY
import vault.medialibrary.jooq.tables.references.MEDIA
import vault.medialibrary.jooq.tables.references.MEDIA_EXTERNAL_ID
import vault.medialibrary.jooq.tables.references.MEDIA_METADATA_SYNC
import vault.medialibrary.jooq.tables.references.WATCH_STATUS
import vault.medialibrary.jooq.tables.references.WATCH_STATUS_SYNC
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.nio.charset.CharacterCodingException
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.time.Clock
import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZoneOffset.UTC
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Base64
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.roundToInt
import kotlin.reflect.KType
import kotlin.reflect.javaType
import kotlin.reflect.typeOf
import kotlin.uuid.Uuid
import kotlin.uuid.toJavaUuid
import com.networknt.schema.Schema as NetworkntSchema
import com.nimbusds.oauth2.sdk.OAuth2Error as NimbusOAuth2Error
import com.nimbusds.oauth2.sdk.device.DeviceCode as NimbusDeviceCode
import io.swagger.v3.oas.models.media.Content as OpenApiContent
import io.swagger.v3.oas.models.media.MediaType as OpenApiMediaType
import io.swagger.v3.oas.models.responses.ApiResponse as OpenApiApiResponse
import org.springframework.http.MediaType as HttpMediaType
import org.springframework.http.MediaType as SpringMediaType

// ===== AccountAccess.kt =====
fun resolveConnection(
    connections: LinkedAccountRepository,
    userId: UUID,
    connectionId: UUID,
    authorizationGeneration: UUID?,
): LinkedAccount {
    val connection = connections.findOwned(userId, connectionId) ?: throw ConnectionNotFoundException()
    if (authorizationGeneration != null && connection.authorizationGeneration != authorizationGeneration) {
        throw ConnectionReauthorizationRequiredException()
    }
    return connection
}

fun resolveConnection(connections: LinkedAccountRepository, ref: AuthorizedAccount): LinkedAccount =
    resolveConnection(connections, ref.owner.value, ref.account.value, ref.authorizationGeneration)

// ===== AccountAuthorizationRepository.kt =====
class AuthorizationAttempt(
    val id: UUID,
    val userId: UUID,
    val state: ByteArray?,
    val expiresAt: Instant,
    val pollIntervalSeconds: Int,
    val leaseId: UUID?,
    val accountId: UUID?,
    val target: AuthorizedAccount? = null,
)

private fun AccountAuthorizationRecord.snapshot(): AuthorizationAttempt {
    val owner = requireNotNull(userId)
    return AuthorizationAttempt(
        id = requireNotNull(id),
        userId = owner,
        state = state,
        expiresAt = requireNotNull(expiresAt).toInstant(),
        pollIntervalSeconds = requireNotNull(pollIntervalSeconds),
        leaseId = leaseId,
        accountId = accountId,
        target = targetId?.let {
            AuthorizedAccount(
                OwnerId(owner),
                LinkedAccountId(it),
                requireNotNull(targetGeneration),
            )
        },
    )
}

/**
 * Shared persistence for ephemeral per-user device-code authorization attempts across all providers.
 */
@Repository
class AccountAuthorizationRepository(private val dsl: DSLContext) {
    fun find(provider: ServiceProvider, userId: UUID, id: UUID): AuthorizationAttempt? = dsl
        .selectFrom(ACCOUNT_AUTHORIZATION)
        .where(
            ACCOUNT_AUTHORIZATION.ID
                .eq(id)
                .and(ACCOUNT_AUTHORIZATION.USER_ID.eq(userId))
                .and(ACCOUNT_AUTHORIZATION.PROVIDER.eq(provider))
                .and(ACCOUNT_AUTHORIZATION.EXPIRES_AT.gt(databaseTimestamp())),
        ).fetchOne()
        ?.snapshot()

    fun create(
        provider: ServiceProvider,
        userId: UUID,
        encryptedState: ByteArray,
        attemptId: UUID,
        expiresInSeconds: Long,
        pollIntervalSeconds: Int,
        target: AuthorizedAccount? = null,
    ): AuthorizationAttempt {
        require(target == null || target.owner.value == userId)
        // A grant can change while the provider issues its device code. Persist only the original grant.
        return dsl
            .fetchOne(
                """
            INSERT INTO account_authorization (
                id, user_id, provider, state, expires_at, poll_interval_seconds, next_poll_at, target_id, target_generation
            )
            SELECT ?, ?, ?::service_provider, ?, statement_timestamp() + (? * INTERVAL '1 second'), ?,
                statement_timestamp() + (? * INTERVAL '1 second'), ?, ?
            WHERE ?::uuid IS NULL OR EXISTS (
                SELECT 1 FROM linked_account
                WHERE id = ? AND user_id = ? AND provider = ?::service_provider AND authorization_generation = ?
            )
            RETURNING *
            """,
                attemptId,
                userId,
                provider.literal,
                encryptedState,
                expiresInSeconds,
                pollIntervalSeconds,
                pollIntervalSeconds,
                target?.account?.value,
                target?.authorizationGeneration,
                target?.account?.value,
                target?.account?.value,
                userId,
                provider.literal,
                target?.authorizationGeneration,
            )?.into(ACCOUNT_AUTHORIZATION)
            ?.snapshot() ?: throw ReconnectMismatchException()
    }

    fun providerFor(userId: UUID, id: UUID): ServiceProvider? = dsl
        .select(ACCOUNT_AUTHORIZATION.PROVIDER)
        .from(ACCOUNT_AUTHORIZATION)
        .where(ACCOUNT_AUTHORIZATION.USER_ID.eq(userId))
        .and(ACCOUNT_AUTHORIZATION.ID.eq(id))
        .and(ACCOUNT_AUTHORIZATION.EXPIRES_AT.gt(databaseTimestamp()))
        .fetchOne(ACCOUNT_AUTHORIZATION.PROVIDER)

    fun claim(provider: ServiceProvider, userId: UUID, id: UUID, leaseDuration: Duration): AuthorizationAttempt? = dsl
        .fetchOne(
            """
        UPDATE account_authorization
        SET lease_id = uuidv7(),
            lease_until = statement_timestamp() + (? * INTERVAL '1 millisecond'),
            next_poll_at = statement_timestamp() + (poll_interval_seconds * INTERVAL '1 second')
        WHERE id = ?
          AND user_id = ?
          AND provider = ?::service_provider
          AND account_id IS NULL
          AND expires_at > statement_timestamp()
          AND next_poll_at <= statement_timestamp()
          AND (lease_until IS NULL OR lease_until <= statement_timestamp())
        RETURNING *
    """,
            leaseDuration.toMillis(),
            id,
            userId,
            provider.literal,
        )?.into(ACCOUNT_AUTHORIZATION)
        ?.snapshot()

    fun checkpoint(id: UUID, leaseId: UUID, encryptedState: ByteArray): Boolean {
        val changed =
            dsl
                .update(ACCOUNT_AUTHORIZATION)
                .set(ACCOUNT_AUTHORIZATION.STATE, encryptedState)
                .where(
                    ACCOUNT_AUTHORIZATION.ID
                        .eq(id)
                        .and(ACCOUNT_AUTHORIZATION.LEASE_ID.eq(leaseId))
                        .and(ACCOUNT_AUTHORIZATION.LEASE_UNTIL.gt(databaseTimestamp()))
                        .and(ACCOUNT_AUTHORIZATION.EXPIRES_AT.gt(databaseTimestamp())),
                ).execute()
        return changed == 1
    }

    fun updateNextPoll(id: UUID, leaseId: UUID, pollIntervalSeconds: Int) {
        val changed = dsl.execute(
            """
            UPDATE account_authorization
            SET poll_interval_seconds = ?,
                next_poll_at = statement_timestamp() + (? * INTERVAL '1 second'),
                lease_id = NULL,
                lease_until = NULL
            WHERE id = ? AND lease_id = ? AND lease_until > clock_timestamp() AND expires_at > clock_timestamp()
        """,
            pollIntervalSeconds,
            pollIntervalSeconds,
            id,
            leaseId,
        )
        if (changed != 1) {
            throw ConnectionBusyException()
        }
    }

    fun release(id: UUID, leaseId: UUID) {
        dsl.execute(
            """
            UPDATE account_authorization
            SET lease_id = NULL,
                lease_until = NULL,
                next_poll_at = GREATEST(next_poll_at, statement_timestamp() + (poll_interval_seconds * INTERVAL '1 second'))
            WHERE id = ? AND lease_id = ?
        """,
            id,
            leaseId,
        )
    }

    /** Records the idempotent completion receipt and wipes secret state atomically; fenced by the active lease. */
    fun complete(id: UUID, leaseId: UUID, accountId: UUID): Boolean {
        val changed =
            dsl
                .update(ACCOUNT_AUTHORIZATION)
                .set(ACCOUNT_AUTHORIZATION.ACCOUNT_ID, accountId)
                .setNull(ACCOUNT_AUTHORIZATION.STATE)
                .setNull(ACCOUNT_AUTHORIZATION.LEASE_ID)
                .setNull(ACCOUNT_AUTHORIZATION.LEASE_UNTIL)
                .where(
                    ACCOUNT_AUTHORIZATION.ID
                        .eq(id)
                        .and(ACCOUNT_AUTHORIZATION.LEASE_ID.eq(leaseId))
                        .and(ACCOUNT_AUTHORIZATION.LEASE_UNTIL.gt(databaseTimestamp()))
                        .and(ACCOUNT_AUTHORIZATION.EXPIRES_AT.gt(databaseTimestamp())),
                ).execute()
        return changed == 1
    }

    fun terminatePoll(id: UUID, leaseId: UUID): Boolean = dsl
        .deleteFrom(ACCOUNT_AUTHORIZATION)
        .where(ACCOUNT_AUTHORIZATION.ID.eq(id))
        .and(ACCOUNT_AUTHORIZATION.ACCOUNT_ID.isNull)
        .and(ACCOUNT_AUTHORIZATION.LEASE_ID.eq(leaseId))
        .and(ACCOUNT_AUTHORIZATION.LEASE_UNTIL.gt(databaseTimestamp()))
        .execute() == 1

    fun cancel(provider: ServiceProvider, userId: UUID, id: UUID): Boolean = dsl
        .deleteFrom(ACCOUNT_AUTHORIZATION)
        .where(
            ACCOUNT_AUTHORIZATION.ID
                .eq(id)
                .and(ACCOUNT_AUTHORIZATION.USER_ID.eq(userId))
                .and(ACCOUNT_AUTHORIZATION.PROVIDER.eq(provider))
                .and(ACCOUNT_AUTHORIZATION.ACCOUNT_ID.isNull),
        ).execute() > 0

    fun deleteExpired(): Int = dsl
        .deleteFrom(ACCOUNT_AUTHORIZATION)
        .where(ACCOUNT_AUTHORIZATION.EXPIRES_AT.le(databaseTimestamp()))
        .execute()
}

// ===== AccountDisconnectionService.kt =====
interface ProviderConnectionRevoker {
    val provider: ServiceProvider

    fun revoke(account: LinkedAccount)
}

@Service
class AccountDisconnectionService(
    private val accounts: LinkedAccountRepository,
    revokers: List<ProviderConnectionRevoker>,
) {
    private val byProvider = indexByProvider(revokers) { it.provider }

    fun disconnect(userId: UUID, accountId: UUID) {
        val account = accounts.findOwned(userId, accountId) ?: throw ConnectionNotFoundException()
        // Keep the remote call outside a transaction. Delete only the grant we attempted to revoke.
        byProvider[account.provider]?.revoke(account)
        accounts.deleteOwned(account)
    }
}

// ===== ActivityBoundaryInterceptor.kt =====
private val activityBoundaryInterceptorLogger = KotlinLogging.logger("vault.medialibrary.ActivityBoundaryInterceptor")
private const val METRIC_ACTIVITY_FAILURES = "media.library.activity.failures"
private const val METRIC_ACTIVITY_DURATION = "media.library.activity"
private const val TAG_ACTIVITY = "activity"
private const val TAG_CATEGORY = "category"
private const val TAG_RETRYABLE = "retryable"
private const val TAG_OUTCOME = "outcome"

private enum class ActivityOutcome(val tag: String) {
    COMPLETED("completed"),
    CANCELLED("cancelled"),
    FAILED("failed"),
}

/** Computes the effective deadline for an activity attempt, respecting both start-to-close and schedule-to-close. */
internal fun ActivityInfo.effectiveDeadline(): Instant {
    val attemptDeadline = Instant.ofEpochMilli(startedTimestamp).plus(startToCloseTimeout)
    return if (scheduleToCloseTimeout.isZero) {
        attemptDeadline
    } else {
        val scheduledDeadline = Instant.ofEpochMilli(scheduledTimestamp).plus(scheduleToCloseTimeout)
        minOf(attemptDeadline, scheduledDeadline)
    }
}

/**
 * Temporal worker interceptor that applies bounded metrics, structured failure logging,
 * and sanitized [io.temporal.failure.ApplicationFailure] translation uniformly across all activities.
 */
@Component
class ActivityBoundaryInterceptor internal constructor(
    private val metrics: MeterRegistry,
    private val translator: ActivityFailureTranslator,
    @param:Value("\${app.build.sha:dev}")
    private val buildSha: String = "dev",
) : WorkerInterceptorBase() {
    override fun interceptActivity(next: ActivityInboundCallsInterceptor): ActivityInboundCallsInterceptor =
        object : ActivityInboundCallsInterceptorBase(next) {
            private lateinit var context: ActivityExecutionContext

            override fun init(context: ActivityExecutionContext) {
                this.context = context
                super.init(context)
            }

            override fun execute(
                input: ActivityInboundCallsInterceptor.ActivityInput,
            ): ActivityInboundCallsInterceptor.ActivityOutput {
                val info = context.info
                val sample = Timer.start(metrics)
                var outcome = ActivityOutcome.COMPLETED
                try {
                    return super.execute(input)
                } catch (cancelled: ActivityCompletionException) {
                    outcome = ActivityOutcome.CANCELLED
                    throw cancelled
                } catch (failure: ApplicationFailure) {
                    outcome = ActivityOutcome.FAILED
                    throw failure
                } catch (error: Exception) {
                    outcome = ActivityOutcome.FAILED
                    val translated = translator.translateWithDiagnostics(error)
                    metrics
                        .counter(
                            METRIC_ACTIVITY_FAILURES,
                            TAG_ACTIVITY,
                            info.activityType,
                            TAG_CATEGORY,
                            translated.category,
                            TAG_RETRYABLE,
                            translated.retryable.toString(),
                        ).increment()
                    activityBoundaryInterceptorLogger.atWarn {
                        message = "Activity failed"
                        payload =
                            buildMap {
                                put("failureType", error.javaClass.simpleName)
                                put("failureCategory", translated.category)
                                put("retryable", translated.retryable)
                                translated.httpStatus?.let { put("httpStatus", it) }
                                put("workflowId", info.workflowId)
                                put("runId", info.workflowRunId)
                                put("activityId", info.activityId)
                                put("activityType", info.activityType)
                                put("attempt", info.attempt)
                                put("buildSha", buildSha)
                            }
                    }
                    throw translated.failure
                } finally {
                    // Bounded tags only: entry/user/workflow identifiers belong in logs, never metric labels.
                    sample.stop(
                        Timer
                            .builder(METRIC_ACTIVITY_DURATION)
                            .tag(TAG_ACTIVITY, info.activityType)
                            .tag(TAG_OUTCOME, outcome.tag)
                            .register(metrics),
                    )
                }
            }
        }
}

// ===== ActivityFailureTranslator.kt =====
internal data class TranslatedActivityFailure(
    val failure: ApplicationFailure,
    val category: String,
    val retryable: Boolean,
    val httpStatus: Int? = null,
)

/**
 * Translates activity exceptions into sanitized Temporal [ApplicationFailure]s.
 * Raw provider/SQL/model exceptions never become causes or details in persisted Temporal history.
 */
@Component
internal class ActivityFailureTranslator(
    private val classifiers: List<FailureClassifier> = emptyList(),
    private val clock: Clock,
) {
    fun translate(error: Exception): ApplicationFailure = translateWithDiagnostics(error).failure

    fun translateWithDiagnostics(error: Exception): TranslatedActivityFailure {
        for (classifier in classifiers) {
            val classified = classifier.classify(error, clock)
            if (classified != null) {
                return toTranslatedFailure(classified)
            }
        }
        val classification =
            when (error) {
                is RestClientResponseException -> classifyHttpFailure(
                    error,
                    error.statusCode.value(),
                    error.responseHeaders?.getFirst(HttpHeaders.RETRY_AFTER)?.let { parseRetryAfterOrNull(it, clock) },
                )

                is ConnectionReauthorizationRequiredException ->
                    FailureClassification.NonRetryable(error.javaClass.simpleName, FailureCategory.AUTH_FAILED)

                is UpstreamServiceException -> if (error.retryable) {
                    FailureClassification.Retryable(
                        error.javaClass.simpleName,
                        category = FailureCategory.UPSTREAM_UNAVAILABLE,
                    )
                } else {
                    FailureClassification.NonRetryable(error.javaClass.simpleName, FailureCategory.UNKNOWN)
                }

                is RestClientException,
                is TransientDataAccessException,
                is DataAccessResourceFailureException,
                is ConnectionBusyException,
                is UnstableInventoryException,
                -> {
                    FailureClassification.Retryable(
                        error.javaClass.simpleName,
                        category = FailureCategory.TRANSIENT,
                    )
                }

                is InterruptedException -> {
                    Thread.currentThread().interrupt()
                    FailureClassification.Retryable(
                        error.javaClass.simpleName,
                        category = FailureCategory.TRANSIENT,
                    )
                }

                is IllegalArgumentException -> {
                    FailureClassification.NonRetryable(
                        error.javaClass.simpleName,
                        category = FailureCategory.INVALID_REQUEST,
                    )
                }

                else -> {
                    FailureClassification.NonRetryable(
                        error.javaClass.simpleName,
                        category = FailureCategory.UNKNOWN,
                    )
                }
            }
        return toTranslatedFailure(classification)
    }

    private fun toTranslatedFailure(classification: FailureClassification): TranslatedActivityFailure =
        when (classification) {
            is FailureClassification.Retryable -> {
                TranslatedActivityFailure(
                    failure =
                    ApplicationFailure.newFailureWithCauseAndDelay(
                        "Activity temporarily unavailable",
                        classification.type,
                        null,
                        classification.retryAfter,
                    ),
                    category = classification.category.tag,
                    retryable = true,
                    httpStatus = classification.httpStatus,
                )
            }

            is FailureClassification.NonRetryable -> {
                TranslatedActivityFailure(
                    failure = ApplicationFailure.newNonRetryableFailure("Activity rejected", classification.type),
                    category = classification.category.tag,
                    retryable = false,
                    httpStatus = classification.httpStatus,
                )
            }
        }
}

// ===== ActivityOptions.kt =====
internal val DEFAULT_RETRY_OPTIONS: RetryOptions =
    RetryOptions
        .newBuilder()
        .setMaximumAttempts(5)
        .build()

internal val CLEANUP_RETRY_OPTIONS: RetryOptions =
    RetryOptions
        .newBuilder()
        .setMaximumInterval(Duration.ofSeconds(30))
        .build()

internal val SHORT_INVENTORY_ACTIVITY_OPTIONS: ActivityOptions =
    ActivityOptions
        .newBuilder()
        .setStartToCloseTimeout(Duration.ofSeconds(45))
        .setRetryOptions(DEFAULT_RETRY_OPTIONS)
        .build()

internal val IDENTIFICATION_SELECTION_ACTIVITY_OPTIONS: ActivityOptions =
    ActivityOptions
        .newBuilder()
        .setStartToCloseTimeout(Duration.ofSeconds(30))
        .setRetryOptions(DEFAULT_RETRY_OPTIONS)
        .build()

internal val MAINTENANCE_ACTIVITY_OPTIONS: ActivityOptions =
    ActivityOptions
        .newBuilder()
        .setStartToCloseTimeout(Duration.ofSeconds(30))
        .setScheduleToCloseTimeout(Duration.ofMinutes(2))
        .setRetryOptions(DEFAULT_RETRY_OPTIONS)
        .build()

internal val STALE_ENTRY_PURGE_ACTIVITY_OPTIONS: ActivityOptions =
    ActivityOptions
        .newBuilder()
        .setStartToCloseTimeout(Duration.ofSeconds(30))
        .setScheduleToCloseTimeout(Duration.ofMinutes(10))
        .setRetryOptions(DEFAULT_RETRY_OPTIONS)
        .build()

internal fun scanCleanupActivityOptions(policy: ScanPolicy): ActivityOptions = SHORT_INVENTORY_ACTIVITY_OPTIONS
    .toBuilder()
    .setScheduleToCloseTimeout(policy.cleanupTimeout)
    .setRetryOptions(CLEANUP_RETRY_OPTIONS)
    .build()

internal fun scanActivityOptions(policy: ScanPolicy): ActivityOptions =
    heartbeatActivity(policy.attemptTimeout, policy.totalTimeout, policy.heartbeatTimeout, policy.maxAttempts)

internal fun identificationActivityOptions(policy: IdentificationPolicy): ActivityOptions =
    heartbeatActivity(policy.attemptTimeout, policy.totalTimeout, policy.heartbeatTimeout, policy.maxAttempts)

private fun heartbeatActivity(
    attempt: Duration,
    total: Duration,
    heartbeat: Duration,
    maxAttempts: Int,
): ActivityOptions = ActivityOptions
    .newBuilder()
    .setStartToCloseTimeout(attempt)
    .setScheduleToCloseTimeout(total)
    .setHeartbeatTimeout(heartbeat)
    .setCancellationType(ActivityCancellationType.WAIT_CANCELLATION_COMPLETED)
    .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(maxAttempts).build())
    .build()

// ===== AiFailureClassifier.kt =====
private const val INSUFFICIENT_QUOTA_TYPE = "insufficient_quota"
private const val RATE_LIMIT_EXCEEDED_CODE = "rate_limit_exceeded"
private const val SERVER_ERROR_CODE = "server_error"
private const val MAX_CAUSE_DEPTH = 16
private val QUOTA_EXHAUSTED_CODES =
    setOf("insufficient_quota", "billing_hard_limit_reached", "credit_balance_exhausted")

private fun Throwable.providerCauses(): Sequence<Throwable> = generateSequence(this) { it.cause }.take(MAX_CAUSE_DEPTH)

// Classify SDK exceptions first so wrapped provider errors retain their specific retry rules.
@Component
class SpringAiFailureClassifier : FailureClassifier {
    override fun classify(error: Throwable, clock: Clock): FailureClassification? = if (error is TransientAiException) {
        FailureClassification.Retryable(error.javaClass.simpleName)
    } else {
        null
    }
}

@Component
@Order(0)
@ConditionalOnProperty(name = ["spring.ai.model.chat"], havingValue = "openai", matchIfMissing = true)
class OpenAiFailureClassifier : FailureClassifier {
    override fun classify(error: Throwable, clock: Clock): FailureClassification? =
        error.providerCauses().firstNotNullOfOrNull { classifyCause(it, clock) }

    private fun classifyCause(error: Throwable, clock: Clock): FailureClassification? = when (error) {
        is OpenAIServiceException -> {
            val status = error.statusCode()
            val quotaExhausted =
                error.type().orElse("") == INSUFFICIENT_QUOTA_TYPE ||
                    error.code().orElse("") in QUOTA_EXHAUSTED_CODES
            if (quotaExhausted) {
                FailureClassification.NonRetryable(
                    type = error.javaClass.simpleName,
                    category = FailureCategory.QUOTA_EXHAUSTED,
                    httpStatus = status,
                )
            } else {
                val delay = error
                    .headers()
                    .values(HttpHeaders.RETRY_AFTER)
                    .firstOrNull()
                    ?.let { parseRetryAfterOrNull(it, clock) }
                classifyHttpFailure(error, status, delay, retryConflict = true)
            }
        }

        is OpenAiResponsesException -> {
            when (error.code) {
                RATE_LIMIT_EXCEEDED_CODE -> {
                    FailureClassification.Retryable(
                        type = error.javaClass.simpleName,
                        category = FailureCategory.RATE_LIMITED,
                    )
                }

                SERVER_ERROR_CODE -> {
                    FailureClassification.Retryable(
                        type = error.javaClass.simpleName,
                        category = FailureCategory.UPSTREAM_UNAVAILABLE,
                    )
                }

                in QUOTA_EXHAUSTED_CODES -> {
                    FailureClassification.NonRetryable(
                        type = error.javaClass.simpleName,
                        category = FailureCategory.QUOTA_EXHAUSTED,
                    )
                }

                else -> {
                    FailureClassification.NonRetryable(
                        type = error.javaClass.simpleName,
                        category = FailureCategory.INVALID_REQUEST,
                    )
                }
            }
        }

        is OpenAIIoException -> {
            FailureClassification.Retryable(
                type = error.javaClass.simpleName,
                category = FailureCategory.NETWORK_IO,
            )
        }

        else -> {
            null
        }
    }
}

@Component
@Order(0)
@ConditionalOnProperty(name = ["spring.ai.model.chat"], havingValue = "google-genai")
class GeminiFailureClassifier : FailureClassifier {
    override fun classify(error: Throwable, clock: Clock): FailureClassification? {
        // Spring AI wraps Google SDK errors; classify the typed cause without retaining private diagnostics.
        val cause =
            error
                .providerCauses()
                .firstOrNull { it is ApiException || it is GenAiIOException }
                ?: return null
        return when (cause) {
            is ApiException -> classifyHttpFailure(cause, cause.code(), retryConflict = true)

            is GenAiIOException -> {
                FailureClassification.Retryable(
                    type = cause.javaClass.simpleName,
                    category = FailureCategory.NETWORK_IO,
                )
            }

            else -> {
                null
            }
        }
    }
}

// ===== ApiExceptionHandler.kt =====
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
class ApiExceptionHandler(private val clock: Clock) {
    @ExceptionHandler(InvalidPlaybackTicketException::class)
    fun expiredPlayback(error: InvalidPlaybackTicketException): ProblemDetail =
        problem(HttpStatus.GONE, error, "playback-link-invalid").apply {
            // Spring otherwise populates instance with the entire bearer URL.
            instance = URI.create("urn:media-library:playback")
        }

    @ExceptionHandler(PlaybackCopyNotFoundException::class)
    fun missingCopy(error: PlaybackCopyNotFoundException): ProblemDetail =
        problem(HttpStatus.NOT_FOUND, error, "playback-copy-unavailable")

    @ExceptionHandler(PlaybackUnavailableException::class)
    fun unavailablePlayback(error: PlaybackUnavailableException): ProblemDetail =
        problem(HttpStatus.CONFLICT, error, "playback-unavailable")

    @ExceptionHandler(
        ConnectionNotFoundException::class,
        LibraryMovieNotFoundException::class,
        InventoryAccountNotFoundException::class,
    )
    fun notFound(error: RuntimeException): ProblemDetail = problem(HttpStatus.NOT_FOUND, error, "resource-not-found")

    @ExceptionHandler(
        AuthorizationNotFoundException::class,
        DeviceAuthorizationExpiredException::class,
        SimklDeviceSessionExpiredException::class,
    )
    fun gone(error: RuntimeException): ProblemDetail = problem(HttpStatus.GONE, error, "authorization-expired")

    @ExceptionHandler(
        DeviceAuthorizationConflictException::class,
        AccountLimitException::class,
        ReconnectMismatchException::class,
    )
    fun conflict(error: RuntimeException): ProblemDetail = problem(
        HttpStatus.CONFLICT,
        error,
        when (error) {
            is AccountLimitException -> "account-limit"
            is ReconnectMismatchException -> "reconnect-mismatch"
            else -> "authorization-conflict"
        },
    )

    @ExceptionHandler(
        InvalidCursorException::class,
        InvalidSyncCursorException::class,
        UnsupportedProviderException::class,
    )
    fun badRequest(error: RuntimeException): ProblemDetail = problem(
        HttpStatus.BAD_REQUEST,
        error,
        if (error is UnsupportedProviderException) {
            "unsupported-provider"
        } else {
            "invalid-cursor"
        },
    )

    @ExceptionHandler(ProviderNotConfiguredException::class)
    fun serviceUnavailable(error: RuntimeException): ProblemDetail =
        problem(HttpStatus.SERVICE_UNAVAILABLE, error, "provider-not-configured")

    @ExceptionHandler(SimklAuthorizationDeniedException::class)
    fun forbidden(error: RuntimeException): ProblemDetail = problem(HttpStatus.FORBIDDEN, error, "authorization-denied")

    @ExceptionHandler(SimklOAuthRejectedException::class)
    fun unauthorized(error: RuntimeException): ProblemDetail =
        problem(HttpStatus.UNAUTHORIZED, error, "provider-authorization-rejected")

    @ExceptionHandler(ConnectionBusyException::class)
    fun connectionBusy(error: ConnectionBusyException): ResponseEntity<ProblemDetail> = ResponseEntity
        .status(HttpStatus.CONFLICT)
        .header(HttpHeaders.RETRY_AFTER, "1")
        .body(problem(HttpStatus.CONFLICT, error, "connection-busy"))

    @ExceptionHandler(ConnectionReauthorizationRequiredException::class)
    fun reauthorize(error: ConnectionReauthorizationRequiredException): ProblemDetail =
        problem(HttpStatus.CONFLICT, error, "connection-reauthorization-required")

    @ExceptionHandler(SimklRateLimitException::class)
    fun rateLimited(error: SimklRateLimitException): ResponseEntity<ProblemDetail> = throttled(error.retryAfterSeconds)

    private fun throttled(delaySeconds: Long?): ResponseEntity<ProblemDetail> = ResponseEntity
        .status(HttpStatus.TOO_MANY_REQUESTS)
        .headers { headers -> delaySeconds?.let { headers[HttpHeaders.RETRY_AFTER] = it.toString() } }
        .body(apiProblem(HttpStatus.TOO_MANY_REQUESTS, "provider-rate-limited", "Provider rate limit reached"))

    private fun problem(status: HttpStatus, error: RuntimeException, type: String): ProblemDetail =
        apiProblem(status, type, error.message ?: "Request could not be completed")

    @ExceptionHandler(AccessDeniedException::class)
    fun accessDenied(): ProblemDetail = apiProblem(HttpStatus.FORBIDDEN, "access-denied", "Access denied")

    // Only forward a parsed delay. The original URL, headers and response body can contain credentials.
    @ExceptionHandler(RestClientResponseException::class)
    fun providerResponse(error: RestClientResponseException): ResponseEntity<ProblemDetail> {
        val delay = error.responseHeaders
            ?.getFirst(HttpHeaders.RETRY_AFTER)
            ?.let { parseRetryAfterOrNull(it, clock) }
            ?.toSecondsCeiling()
        if (error.statusCode.value() == HttpStatus.TOO_MANY_REQUESTS.value()) {
            return throttled(delay)
        }
        return ResponseEntity
            .status(HttpStatus.BAD_GATEWAY)
            .headers { headers ->
                if (error.statusCode.is5xxServerError && delay != null) {
                    headers[HttpHeaders.RETRY_AFTER] = delay.toString()
                }
            }.body(providerFailure(error))
    }

    @ExceptionHandler(UpstreamServiceException::class, RestClientException::class)
    fun providerFailure(error: RuntimeException): ProblemDetail {
        val detail = if (error is UpstreamServiceException) {
            error.message ?: "Request could not be completed"
        } else {
            "Provider request failed. Retry shortly."
        }
        return apiProblem(HttpStatus.BAD_GATEWAY, "provider-unavailable", detail)
    }
}

// ===== ApiProblem.kt =====

/** Supply a stable type and a public detail. Provider bodies and diagnostic exceptions stay private. */
fun apiProblem(status: HttpStatus, type: String, detail: String): ProblemDetail =
    ProblemDetail.forStatusAndDetail(status, detail).apply {
        this.type = URI.create("urn:media-library:$type")
    }

// ===== ApiProblemDocumentation.kt =====

/** MVC produces ProblemDetail. Security and proxy failures can also have an empty body. */
@Component
internal class ApiProblemDocumentation : OpenApiCustomizer {
    override fun customise(openApi: OpenAPI) {
        val problem = ObjectSchema()
            .addProperty("type", StringSchema().format("uri-reference"))
            .addProperty("title", StringSchema())
            .addProperty("status", IntegerSchema())
            .addProperty("detail", StringSchema())
            .addProperty("instance", StringSchema().format("uri-reference"))
        openApi.components.addSchemas("ApiProblem", problem)
        val response = OpenApiApiResponse()
            .description("Request failed. The response may include problem details.")
            .content(
                OpenApiContent().addMediaType(
                    APPLICATION_PROBLEM_JSON_VALUE,
                    OpenApiMediaType().schema(ObjectSchema().`$ref`("#/components/schemas/ApiProblem")),
                ),
            )
        openApi.components.addResponses("ApiError", response)
        openApi.paths.values.flatMap { it.readOperations() }.forEach { operation ->
            operation.responses.putIfAbsent("default", OpenApiApiResponse().`$ref`("#/components/responses/ApiError"))
        }
    }
}

// ===== AppOidcUserService.kt =====
private val appOidcUserServiceLogger = KotlinLogging.logger("vault.medialibrary.AppOidcUserService")

/** Maps a verified OIDC identity (issuer + subject) to a local app user. */
@Component
class AppOidcUserService(private val users: UserRepository) : OidcUserService() {
    override fun loadUser(request: OidcUserRequest): AppPrincipal {
        // The provider user-info call completes before the local write transaction starts.
        val oidc = super.loadUser(request)
        val token = oidc.idToken
        val issuer = token.issuer?.toString()
        val subject = token.subject
        // A UserInfo verification flag applies only to its own address.
        val info = oidc.userInfo
        val email = token.email ?: info?.email
        val verified = token.email?.let { token.emailVerified }
            ?: (info?.email == email && info?.emailVerified == true)
        if (issuer.isNullOrBlank() || subject.isNullOrBlank() || email.isNullOrBlank() || !verified) {
            throw OAuth2AuthenticationException(
                OAuth2Error("unverified_email", "A verified identity with email address is required", null),
            )
        }
        val user = users.recordSignIn(LoginIdentity(issuer, subject), email, oidc.fullName)
        appOidcUserServiceLogger.atInfo {
            message = "App user signed in"
            payload = mapOf("userId" to user.id)
        }
        return AppPrincipal(user.id, oidc)
    }
}

// ===== AppPrincipal.kt =====

/** An OIDC-authenticated session bound to its local app user. Persisted in the HTTP session. */
class AppPrincipal(
    val userId: UUID,
    oidcUser: OidcUser,
) : DefaultOidcUser(oidcUser.authorities, oidcUser.idToken, oidcUser.userInfo) {
    override fun getName(): String = userId.toString()

    private companion object {
        private const val serialVersionUID = 1L
    }
}

// ===== AppUser.kt =====
data class AppUser(
    val id: UUID,
    val email: String,
    val displayName: String?,
)

/** Stable OIDC key. Email and display name can change between sign-ins. */
data class LoginIdentity(
    val issuer: String,
    val subject: String,
)

// ===== ArtworkPath.kt =====
internal fun artworkPath(raw: String?): String? = raw?.takeIf { path ->
    path.split('/').all { segment ->
        segment.isNotEmpty() && segment != "." && segment != ".." &&
            segment.all { it.isLetterOrDigit() || it in "-_." }
    }
}

// ===== AuthController.kt =====
internal class CsrfHeaders(
    val headerName: String,
    val token: String,
)

@RestController
internal class AuthController {
    @GetMapping("/api/auth/csrf", produces = [SpringMediaType.APPLICATION_JSON_VALUE])
    fun getCsrfToken(
        @Parameter(hidden = true)
        token: CsrfToken,
    ): CsrfHeaders = CsrfHeaders(token.headerName, token.token)
}

// ===== AuthorizationTimeouts.kt =====

/** Leases must at least cover one provider exchange. Database fencing still guards longer operations. */
@Component
@EnableConfigurationProperties(HttpClientsProperties::class)
class AuthorizationTimeouts(
    connections: ConnectionProperties,
    device: DeviceAuthorizationProperties,
    realDebrid: RealDebridProperties,
    simkl: SimklProperties,
    private val http: HttpClientsProperties,
    private val clients: HttpServiceClientProperties,
) {
    init {
        require(http.redirects == HttpRedirects.DONT_FOLLOW) { "spring.http.clients.redirects must be dont-follow" }
        val oauth = requestBudget() + realDebrid.requestWaitTimeout
        val profile = requestBudget("realdebrid") + realDebrid.requestWaitTimeout
        val approval = maxOf(oauth, profile)
        require(device.authorizationLease > approval) {
            "app.real-debrid.authorization-lease must exceed the Real-Debrid request budget ($approval)"
        }
        require(connections.refreshLease > oauth) {
            "app.connections.refresh-lease must exceed the Real-Debrid OAuth request budget ($oauth)"
        }
        val simklProfile = requestBudget("simkl-authed")
        requestBudget("simkl-public")
        if (simkl.configured) {
            // Nimbus uses the same timeout for connecting and reading.
            val token = simkl.requestTimeout.multipliedBy(2)
            require(connections.refreshLease > token) {
                "app.connections.refresh-lease must exceed the Simkl token request budget ($token)"
            }
            val simklApproval = token + simklProfile + simkl.requestWaitTimeout
            require(simkl.authorizationLease > simklApproval) {
                "app.simkl.authorization-lease must cover token polling and profile lookup ($simklApproval)"
            }
        }
    }

    // Named Spring HTTP services override individual defaults. OAuth uses the base RestClient.
    private fun requestBudget(group: String? = null): Duration {
        val prefix = group?.let { "spring.http.serviceclient.$it" } ?: "spring.http.clients"
        val client = group?.let { clients.get(it) }
        if (group != null) {
            val uri = client?.baseUrl?.let { runCatching { URI.create(it) }.getOrNull() }
            requireHttpBaseUri(requireNotNull(uri) { "$prefix.base-url must be a valid URL" }, "$prefix.base-url")
            require(client.redirects == null || client.redirects == HttpRedirects.DONT_FOLLOW) {
                "$prefix.redirects must be dont-follow"
            }
        }
        val connect = requireNotNull(client?.connectTimeout ?: http.connectTimeout) { "Set $prefix.connect-timeout" }
        val read = requireNotNull(client?.readTimeout ?: http.readTimeout) { "Set $prefix.read-timeout" }
        require(connect >= Duration.ofMillis(1) && read >= Duration.ofMillis(1)) {
            "$prefix connect and read timeouts must be at least 1ms"
        }
        return connect + read
    }
}

// ===== AuthorizedAccount.kt =====
@JvmInline
value class OwnerId(val value: UUID)

@JvmInline
value class LinkedAccountId(val value: UUID)

/** Ownership- and credential-generation-fenced handle to a user's service connection. */
data class AuthorizedAccount(
    val owner: OwnerId,
    val account: LinkedAccountId,
    val authorizationGeneration: UUID,
)

// ===== BuildMetadataConfiguration.kt =====
private const val DEFAULT_BUILD_SHA = "dev"
private val buildMetadataConfigurationLogger = KotlinLogging.logger("vault.medialibrary.BuildMetadataConfiguration")
private val VALID_BUILD_SHA = Regex("^(dev|[0-9a-f]{7,64})$")

internal fun normalizeBuildSha(raw: String?): String =
    raw?.trim()?.takeIf { VALID_BUILD_SHA.matches(it) } ?: DEFAULT_BUILD_SHA

@ConfigurationProperties("app.build")
class BuildMetadata(
    sha: String?,
    val id: String = "local",
    val cloudRunRevision: String? = null,
) {
    val commit = normalizeBuildSha(sha)
}

@Configuration(proxyBeanMethods = false)
internal class BuildMetadataConfiguration(private val build: BuildMetadata) {
    @Bean
    fun requestDiagnostics(): FilterRegistrationBean<RequestDiagnosticsFilter> =
        FilterRegistrationBean(RequestDiagnosticsFilter(build.commit)).apply {
            // Inside Spring's HTTP observation, before Spring Security can reject the request.
            order = Ordered.HIGHEST_PRECEDENCE + 2
            setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.ASYNC, DispatcherType.ERROR)
        }

    @Bean
    fun buildIdentityStartupLogger(
        @Value("\${spring.application.name:media-library}") appName: String,
    ): ApplicationListener<ApplicationReadyEvent> = ApplicationListener {
        buildMetadataConfigurationLogger.atInfo {
            message = "Application ready"
            payload = buildMap {
                put("service", appName)
                put("buildId", build.id)
                build.cloudRunRevision?.takeIf { it.isNotBlank() }?.let { put("cloudRunRevision", it) }
            }
        }
    }
}

// ===== CastMember.kt =====
data class CastMember(
    val id: Long,
    val name: String,
    val character: String?,
    val profileUrl: String?,
)

// ===== Connection.kt =====
enum class ConnectionStatus {
    ACTIVE,
    REAUTHORIZATION_REQUIRED,
}

data class Connection(
    val id: UUID,
    val externalAccountId: String,
    val provider: ServiceProvider,
    val status: ConnectionStatus = ConnectionStatus.ACTIVE,
    val lastSyncedAt: Instant? = null,
    val accountUrl: URI? = null,
)

internal fun ServiceProvider.accountUrl(externalAccountId: String): URI = when (this) {
    ServiceProvider.real_debrid -> URI.create("https://real-debrid.com/account")

    ServiceProvider.simkl ->
        UriComponentsBuilder
            .fromUriString("https://simkl.com/{id}/")
            .buildAndExpand(externalAccountId)
            .encode()
            .toUri()
}

// ===== ConnectionAuthorization.kt =====
enum class ConnectionAuthorizationStatus {
    PENDING,
    COMPLETED,
}

data class DeviceCodeFlow(
    val userCode: String,
    val verificationUrl: URI,
    val pollIntervalSeconds: Int,
)

@Schema(
    oneOf = [ConnectionAuthorization.Pending::class, ConnectionAuthorization.Completed::class],
    discriminatorProperty = "status",
    discriminatorMapping = [
        DiscriminatorMapping(value = "PENDING", schema = ConnectionAuthorization.Pending::class),
        DiscriminatorMapping(value = "COMPLETED", schema = ConnectionAuthorization.Completed::class),
    ],
)
sealed interface ConnectionAuthorization {
    val id: UUID
    val provider: ServiceProvider
    val status: ConnectionAuthorizationStatus
    val expiresAt: Instant

    data class Pending(
        override val id: UUID,
        override val provider: ServiceProvider,
        override val expiresAt: Instant,
        val flow: DeviceCodeFlow,
    ) : ConnectionAuthorization {
        @get:Schema(allowableValues = ["PENDING"])
        override val status: ConnectionAuthorizationStatus = ConnectionAuthorizationStatus.PENDING
    }

    data class Completed(
        override val id: UUID,
        override val provider: ServiceProvider,
        override val expiresAt: Instant,
        val connectionId: UUID,
    ) : ConnectionAuthorization {
        @get:Schema(allowableValues = ["COMPLETED"])
        override val status: ConnectionAuthorizationStatus = ConnectionAuthorizationStatus.COMPLETED
    }
}

// ===== ConnectionAuthorizationController.kt =====
private const val AUTHORIZATIONS_PATH = "/api/connection-authorizations"

data class CreateConnectionAuthorizationRequest(
    val provider: ServiceProvider,
    val connectionId: UUID? = null,
)

/** Generic provider-routed device authorization controller (`/api/connection-authorizations`). */
@RestController
@RequestMapping(AUTHORIZATIONS_PATH, produces = [SpringMediaType.APPLICATION_JSON_VALUE])
internal class ConnectionAuthorizationController(private val authorizations: ConnectionAuthorizationService) {
    @PostMapping(consumes = [SpringMediaType.APPLICATION_JSON_VALUE])
    @ResponseStatus(HttpStatus.CREATED)
    fun createConnectionAuthorization(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @Valid
        @RequestBody
        request: CreateConnectionAuthorizationRequest,
    ): ResponseEntity<ConnectionAuthorization.Pending> {
        val started = authorizations.start(principal.userId, request.provider, request.connectionId)
        return ResponseEntity.created(URI.create("$AUTHORIZATIONS_PATH/${started.id}")).body(started)
    }

    @GetMapping("/{id}")
    fun getConnectionAuthorization(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
    ): ConnectionAuthorization = authorizations.find(principal.userId, id)

    @PostMapping("/{id}/complete")
    @ApiResponses(
        ApiResponse(
            responseCode = "200",
            description = "Authorization completed and connection linked",
            content = [
                Content(
                    mediaType = SpringMediaType.APPLICATION_JSON_VALUE,
                    schema = Schema(implementation = ConnectionAuthorization.Completed::class),
                ),
            ],
        ),
        ApiResponse(
            responseCode = "202",
            description = "Approval pending; poll again after Retry-After seconds",
            headers = [Header(name = HttpHeaders.RETRY_AFTER, schema = Schema(type = "integer"))],
            content = [
                Content(
                    mediaType = SpringMediaType.APPLICATION_JSON_VALUE,
                    schema = Schema(implementation = ConnectionAuthorization.Pending::class),
                ),
            ],
        ),
    )
    fun completeConnectionAuthorization(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
    ): ResponseEntity<ConnectionAuthorization> = when (val result = authorizations.complete(principal.userId, id)) {
        is ConnectionAuthorization.Pending -> {
            ResponseEntity
                .accepted()
                .header(HttpHeaders.RETRY_AFTER, result.flow.pollIntervalSeconds.toString())
                .body(result)
        }

        is ConnectionAuthorization.Completed -> {
            ResponseEntity.ok(result)
        }
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun cancelConnectionAuthorization(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
    ) {
        authorizations.cancel(principal.userId, id)
    }
}

// ===== ConnectionAuthorizationService.kt =====
@Service
internal class ConnectionAuthorizationService(
    handlers: List<ProviderAuthorizationHandler>,
    private val attempts: AccountAuthorizationRepository,
    private val accounts: LinkedAccountRepository,
) {
    private val handlersByProvider = indexByProvider(handlers) { it.provider }

    fun start(userId: UUID, provider: ServiceProvider, connectionId: UUID?): ConnectionAuthorization.Pending {
        val handler = handlersByProvider[provider] ?: throw UnsupportedProviderException(provider)
        if (connectionId != null) {
            return handler.start(userId, accounts.reconnectTarget(userId, provider, connectionId))
        }
        if (provider.accountCardinality == AccountCardinality.SINGLE && accounts.hasAccount(userId, provider)) {
            throw AccountLimitException()
        }
        return handler.start(userId)
    }

    fun find(userId: UUID, id: UUID): ConnectionAuthorization =
        handler(userId, id)?.find(userId, id) ?: throw AuthorizationNotFoundException()

    fun complete(userId: UUID, id: UUID): ConnectionAuthorization =
        handler(userId, id)?.complete(userId, id) ?: throw AuthorizationNotFoundException()

    fun cancel(userId: UUID, id: UUID) {
        handler(userId, id)?.cancel(userId, id)
    }

    private fun handler(userId: UUID, id: UUID) = attempts.providerFor(userId, id)?.let(handlersByProvider::get)
}

// ===== ConnectionController.kt =====
@RestController
@RequestMapping("/api/connections", produces = [SpringMediaType.APPLICATION_JSON_VALUE])
internal class ConnectionController(
    private val connections: LinkedAccountRepository,
    private val disconnections: AccountDisconnectionService,
) {
    @GetMapping
    fun listConnections(
        @AuthenticationPrincipal
        principal: AppPrincipal,
    ): Items<Connection> = Items(connections.listSummaries(principal.userId))

    @GetMapping("/{id}")
    fun getConnection(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
    ): Connection = connections.summary(principal.userId, id)

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun deleteConnection(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
    ) {
        disconnections.disconnect(principal.userId, id)
    }
}

// ===== ConnectionExceptions.kt =====
class ProviderNotConfiguredException : RuntimeException("This service is not configured on this installation")

class ConnectionNotFoundException : RuntimeException("Connection not found")

class ConnectionBusyException : RuntimeException("Connection credentials changed or are being refreshed; retry shortly")

class ConnectionReauthorizationRequiredException :
    RuntimeException("Service authorization was rejected; reconnect this account")

class ReconnectMismatchException : RuntimeException("Account changed or a different account was approved")

class AuthorizationNotFoundException(message: String = "Authorization expired or not found; start again") :
    RuntimeException(message)

class AccountLimitException : RuntimeException("An account is already linked. Reconnect it or disconnect it first.")

class UnsupportedProviderException(provider: ServiceProvider) : RuntimeException("Unsupported provider: $provider")

// ===== ConnectionProperties.kt =====
@Validated
@ConfigurationProperties("app.connections")
class ConnectionProperties(
    @get:DurationMin(seconds = 1)
    val refreshLease: Duration,
)

// ===== ConnectionScanWorkflow.kt =====
@WorkflowInterface
interface ConnectionScanWorkflow {
    @WorkflowMethod
    fun scan(scope: ScanScope): Long
}

// No Spring bean, clock, HTTP client or database access: only replayable Activity commands.
class ConnectionScanWorkflowImpl : ConnectionScanWorkflow {
    override fun scan(scope: ScanScope): Long {
        val request = scope.request
        val operations = Workflow.newActivityStub(InventoryActivities::class.java, SHORT_INVENTORY_ACTIVITY_OPTIONS)
        var primaryFailure: RuntimeException? = null
        val removed: Long
        try {
            operations.initialize(scope)
            val scan =
                Workflow.newActivityStub(
                    InventoryActivities::class.java,
                    scanActivityOptions(request.policy),
                )
            removed = scan.scan(scope)
        } catch (error: RuntimeException) {
            val cancellation = if (error is ActivityFailure) {
                error.cause as? CanceledFailure
            } else {
                null
            }
            primaryFailure = cancellation ?: error
            throw primaryFailure
        } finally {
            // Cancellation must not cancel the operation that revokes this execution's write permission.
            try {
                Workflow
                    .newDetachedCancellationScope {
                        Workflow
                            .newActivityStub(
                                InventoryActivities::class.java,
                                scanCleanupActivityOptions(request.policy),
                            ).close(scope)
                    }.run()
            } catch (cleanup: ActivityFailure) {
                // Both Activity failures remain in history; cleanup must not replace the original outcome.
                val original = primaryFailure ?: throw cleanup
                original.addSuppressed(cleanup)
                Workflow
                    .getLogger(ConnectionScanWorkflowImpl::class.java)
                    .error("Inventory cleanup failed; preserving the original scan failure or cancellation", cleanup)
            }
        }
        return removed
    }
}

// ===== ConnectionSyncWorkflow.kt =====
private const val SYNC_MEMO_EPOCH = "syncEpoch"

fun connectionSyncWorkflowId(userId: UUID, connectionId: UUID): String = "media-library/sync/$userId/$connectionId"

data class ConnectionSyncCommand
@JsonCreator
constructor(
    @param:JsonProperty("userId")
    val userId: UUID,
    @param:JsonProperty("connectionId")
    val connectionId: UUID,
    @param:JsonProperty("identificationTaskQueue")
    val identificationTaskQueue: String,
)

data class SyncPass
@JsonCreator
constructor(
    @param:JsonProperty("scope")
    val scope: ScanScope,
    @param:JsonProperty("identification")
    val identification: IdentificationPolicy,
)

@WorkflowInterface
interface ConnectionSyncWorkflow {
    @WorkflowMethod
    fun sync(command: ConnectionSyncCommand): SyncResult

    @SignalMethod
    fun requestResync()
}

class ConnectionSyncWorkflowImpl : ConnectionSyncWorkflow {
    private var resyncRequested = false

    override fun requestResync() {
        resyncRequested = true
    }

    override fun sync(command: ConnectionSyncCommand): SyncResult {
        val info = Workflow.getInfo()
        val operations = Workflow.newActivityStub(InventoryActivities::class.java, SHORT_INVENTORY_ACTIVITY_OPTIONS)
        var pass = 0
        var totalResult = SyncResult()
        while (true) {
            resyncRequested = false
            pass += 1
            // A signal requests another pass, never permission to reuse an obsolete grant.
            val current = operations.preparePass(command.userId, command.connectionId)
            Workflow.upsertMemo(mapOf(SYNC_MEMO_EPOCH to current.scope.epoch))
            val scanner =
                Workflow.newChildWorkflowStub(
                    ConnectionScanWorkflow::class.java,
                    childWorkflowOptions("${info.workflowId}/${info.firstExecutionRunId}/scan/$pass", info.taskQueue),
                )
            val removed = scanner.scan(current.scope)
            val identifier =
                Workflow.newChildWorkflowStub(
                    IdentificationWorkflow::class.java,
                    childWorkflowOptions(
                        "${info.workflowId}/${info.firstExecutionRunId}/identify/$pass",
                        command.identificationTaskQueue,
                    ),
                )
            val identified = identifier.identify(IdentificationBatch(current.scope, current.identification))
            totalResult = totalResult + SyncResult(removed = removed) + identified
            Workflow.upsertMemo(mapOf(SYNC_MEMO_RESULT to totalResult))
            if (!resyncRequested) {
                return totalResult
            }
        }
    }
}

// ===== CredentialRefresh.kt =====

/** A lost claim may reuse a rotation, but never a different grant or the same rejected token. */
fun <T> LinkedAccountRepository.refreshOrReuse(
    account: LinkedAccount,
    unavailable: (LinkedAccount?) -> T,
    reuse: (LinkedAccount) -> T,
    refresh: (LinkedAccount) -> T,
): T {
    val claim = claimRefresh(account)
    if (claim != null) {
        return releaseOnFailure(release = { releaseRefresh(claim) }) { refresh(claim) }
    }
    val current = findOwned(account.userId, account.id)
    return when {
        current == null || current.reauthorizationRequired ||
            current.authorizationGeneration != account.authorizationGeneration -> unavailable(current)

        current.credentials.contentEquals(account.credentials) -> throw ConnectionBusyException()

        else -> reuse(current)
    }
}

// ===== CryptoConfiguration.kt =====
@Validated
@ConfigurationProperties("app.crypto")
class CryptoProperties(
    @get:NotBlank
    val keysetJson: String,
)

@Configuration(proxyBeanMethods = false)
internal class CryptoConfiguration {
    @Bean
    fun encryptedJson(properties: CryptoProperties, json: JsonMapper): EncryptedJson =
        EncryptedJson(loadAead(properties.keysetJson), json)
}

internal const val INVALID_KEYSET_MESSAGE = "app.crypto.keyset-json must be a valid Tink AEAD JSON keyset"

internal fun loadAead(keysetJson: String): Aead {
    AeadConfig.register()
    val registry = RegistryConfiguration.get()
    return try {
        TinkJsonProtoKeysetFormat
            .parseKeyset(keysetJson.trim(), registry, InsecureSecretKeyAccess.get())
            .getPrimitive(registry, Aead::class.java)
    } catch (_: GeneralSecurityException) {
        throw IllegalArgumentException(INVALID_KEYSET_MESSAGE)
    }
}

// ===== DatabaseClock.kt =====

/** Reads the current PostgreSQL wall clock (`clock_timestamp()`) for lease/deadline fencing. */
fun databaseTimestamp() = field("clock_timestamp()", OffsetDateTime::class.java)

fun DSLContext.databaseNow(): Instant = select(databaseTimestamp())
    .fetchSingle()
    .value1()
    .toInstant()

// ===== DeviceAuthorizationExceptions.kt =====
class DeviceAuthorizationExpiredException(message: String) : RuntimeException(message)

class DeviceAuthorizationConflictException(message: String = "Device authorization attempt changed; retry") :
    RuntimeException(message)

// ===== DeviceAuthorizationProperties.kt =====
@Validated
@ConfigurationProperties("app.real-debrid")
class DeviceAuthorizationProperties(
    @get:DurationMin(seconds = 1)
    val authorizationLease: Duration,
) {
    init {
        require(authorizationLease >= Duration.ofSeconds(1)) {
            "app.real-debrid.authorization-lease must be at least 1s"
        }
    }
}

// ===== DeviceAuthorizationRepository.kt =====
sealed interface DeviceAuthorizationAttempt {
    val id: UUID
    val userId: UUID
    val expiresAt: Instant
    val interval: Int

    class Pending(
        override val id: UUID,
        override val userId: UUID,
        val state: ByteArray,
        override val expiresAt: Instant,
        override val interval: Int,
    ) : DeviceAuthorizationAttempt

    class Completed(
        override val id: UUID,
        override val userId: UUID,
        override val expiresAt: Instant,
        override val interval: Int,
        val connectionId: UUID,
    ) : DeviceAuthorizationAttempt
}

class ClaimedDeviceAuthorizationAttempt(
    val id: UUID,
    val userId: UUID,
    val state: ByteArray,
    val expiresAt: Instant,
    val interval: Int,
    val leaseId: UUID,
    val target: AuthorizedAccount? = null,
)

/** Real-Debrid facade over the shared [AccountAuthorizationRepository]. */
@Repository
class DeviceAuthorizationRepository(
    private val authorizations: AccountAuthorizationRepository,
    private val codec: EncryptedJson,
    private val settings: DeviceAuthorizationProperties,
) {
    fun find(id: UUID, userId: UUID): DeviceAuthorizationAttempt? = authorizations
        .find(ServiceProvider.real_debrid, userId, id)
        ?.let(::attempt)

    fun cancel(id: UUID, userId: UUID): Boolean = authorizations.cancel(ServiceProvider.real_debrid, userId, id)

    fun create(
        device: DeviceCode,
        userId: UUID,
        target: AuthorizedAccount? = null,
    ): DeviceAuthorizationAttempt.Pending {
        val attemptId = Uuid.generateV7().toJavaUuid()
        return pendingAttempt(
            authorizations.create(
                attemptId = attemptId,
                provider = ServiceProvider.real_debrid,
                userId = userId,
                encryptedState = codec.encrypt(AwaitingApproval(device), approvalContext(userId, attemptId)),
                expiresInSeconds = device.expiresIn,
                pollIntervalSeconds = device.interval,
                target = target,
            ),
        )
    }

    fun claim(id: UUID, userId: UUID): ClaimedDeviceAuthorizationAttempt? = authorizations
        .claim(ServiceProvider.real_debrid, userId, id, settings.authorizationLease)
        ?.let(::claimedAttempt)

    fun checkpoint(attempt: ClaimedDeviceAuthorizationAttempt, state: DeviceAuthorizationState) {
        if (!authorizations.checkpoint(
                attempt.id,
                attempt.leaseId,
                codec.encrypt(state, approvalContext(attempt.userId, attempt.id)),
            )
        ) {
            throw DeviceAuthorizationConflictException()
        }
    }

    fun release(attempt: ClaimedDeviceAuthorizationAttempt) {
        authorizations.release(attempt.id, attempt.leaseId)
    }

    fun complete(attempt: ClaimedDeviceAuthorizationAttempt, connectionId: UUID) {
        if (!authorizations.complete(attempt.id, attempt.leaseId, connectionId)) {
            throw DeviceAuthorizationConflictException()
        }
    }

    private fun attempt(row: AuthorizationAttempt): DeviceAuthorizationAttempt {
        val accountId = row.accountId
        return if (accountId != null) {
            DeviceAuthorizationAttempt.Completed(
                id = row.id,
                userId = row.userId,
                expiresAt = row.expiresAt,
                interval = row.pollIntervalSeconds,
                connectionId = accountId,
            )
        } else {
            pendingAttempt(row)
        }
    }

    private fun pendingAttempt(row: AuthorizationAttempt) = DeviceAuthorizationAttempt.Pending(
        id = row.id,
        userId = row.userId,
        state = requireNotNull(row.state),
        expiresAt = row.expiresAt,
        interval = row.pollIntervalSeconds,
    )

    private fun claimedAttempt(row: AuthorizationAttempt) = ClaimedDeviceAuthorizationAttempt(
        id = row.id,
        userId = row.userId,
        state = requireNotNull(row.state),
        expiresAt = row.expiresAt,
        interval = row.pollIntervalSeconds,
        leaseId = requireNotNull(row.leaseId),
        target = row.target,
    )
}

// ===== DeviceAuthorizationService.kt =====
private val deviceAuthorizationServiceLogger = KotlinLogging.logger("vault.medialibrary.DeviceAuthorizationService")

/** Links a Real-Debrid account to an authenticated app user through Real-Debrid's device flow. */
@Service
class DeviceAuthorizationService(
    private val oauth: RealDebridOAuthClient,
    private val client: RealDebridClient,
    private val attempts: DeviceAuthorizationRepository,
    private val states: DeviceAuthorizationStateCodec,
    private val credentials: EncryptedJson,
    private val connections: LinkedAccountRepository,
    private val transactions: TransactionTemplate,
    private val clock: Clock,
) : ProviderAuthorizationHandler {
    override val provider: ServiceProvider = ServiceProvider.real_debrid

    override fun start(userId: UUID, target: AuthorizedAccount?): ConnectionAuthorization.Pending {
        val device = oauth.start()
        val attempt = attempts.create(device, userId, target)
        deviceAuthorizationServiceLogger.atInfo {
            message = "Device authorization instructions ready"
            payload = mapOf("attemptId" to attempt.id)
        }
        return pendingView(attempt, device)
    }

    override fun find(userId: UUID, attemptId: UUID): ConnectionAuthorization? {
        val saved = attempts.find(attemptId, userId) ?: return null
        return when (saved) {
            is DeviceAuthorizationAttempt.Completed -> completedView(saved, saved.connectionId)

            is DeviceAuthorizationAttempt.Pending -> pendingView(
                saved,
                states.decode(saved.state, saved.userId, saved.id).device,
            )
        }
    }

    override fun cancel(userId: UUID, attemptId: UUID): Boolean {
        val canceled = attempts.cancel(attemptId, userId)
        if (canceled) {
            deviceAuthorizationServiceLogger.atInfo {
                message = "Pending device authorization canceled"
                payload = mapOf("attemptId" to attemptId)
            }
        }
        return canceled
    }

    override fun complete(userId: UUID, attemptId: UUID): ConnectionAuthorization? {
        val saved = attempts.find(attemptId, userId) ?: return null
        when (saved) {
            is DeviceAuthorizationAttempt.Completed -> {
                deviceAuthorizationServiceLogger.atDebug {
                    message = "Device authorization completion receipt reused"
                    payload = mapOf("attemptId" to attemptId)
                }
                connections.requireOwned(userId, saved.connectionId)
                return completedView(saved, saved.connectionId)
            }

            is DeviceAuthorizationAttempt.Pending -> Unit
        }
        val attempt =
            attempts.claim(attemptId, userId) ?: run {
                deviceAuthorizationServiceLogger.atDebug {
                    message = "Device authorization poll deferred"
                    payload = mapOf("attemptId" to attemptId, "retryAfter" to saved.interval)
                }
                return pendingView(saved, states.decode(saved.state, saved.userId, saved.id).device)
            }
        deviceAuthorizationServiceLogger.atDebug {
            message = "Device authorization poll claimed"
            payload = mapOf("attemptId" to attemptId)
        }
        val completed =
            releaseOnFailure(release = { attempts.release(attempt) }) {
                try {
                    completeClaimed(attempt)
                } catch (error: Exception) {
                    // Exception text/cause can contain provider URLs, credentials or personal profile data.
                    deviceAuthorizationServiceLogger.atWarn {
                        message = "Device authorization attempt failed"
                        payload = mapOf("attemptId" to attemptId, "failureType" to error.javaClass.simpleName)
                    }
                    throw error
                }
            }
        // Completion atomically clears the lease. Pending approval still needs a release.
        if (completed != null) {
            return completed
        }
        attempts.release(attempt)
        return pendingView(saved, states.decode(saved.state, saved.userId, saved.id).device)
    }

    private fun completeClaimed(attempt: ClaimedDeviceAuthorizationAttempt): ConnectionAuthorization.Completed? {
        val started = System.nanoTime()
        val authorized =
            when (val state = states.decode(attempt.state, attempt.userId, attempt.id)) {
                is Authorized -> state

                is Approved -> authorize(attempt, state)

                is AwaitingApproval -> {
                    val approved = oauth.credentials(state.device.deviceCode) ?: return null
                    val checkpoint = Approved(state.device, approved)
                    attempts.checkpoint(attempt, checkpoint)
                    deviceAuthorizationServiceLogger.atInfo {
                        message = "Device approval checkpoint saved"
                        payload = mapOf("attemptId" to attempt.id)
                    }
                    authorize(attempt, checkpoint)
                }
            }
        if (!authorized.tokensExpireAt.isAfter(clock.instant())) {
            throw DeviceAuthorizationExpiredException(
                "Authorization token expired; cancel this attempt and start again",
            )
        }
        // Provider calls finish before the short write transaction begins.
        val account = client.user(authorized.tokens.accessToken)
        val secret =
            credentials.encrypt(
                RealDebridCredentials(authorized.credentials, authorized.tokens, authorized.tokensExpireAt),
                credentialContext(attempt.userId, account.id.toString()),
            )
        val connectionId =
            requireNotNull(
                transactions.execute {
                    attempt.target?.let { connections.lockReconnectTarget(it, provider, account.id.toString()) }
                    val linkedId =
                        connections.linkInventoryAccount(
                            provider = ServiceProvider.real_debrid,
                            userId = attempt.userId,
                            externalAccountId = account.id.toString(),
                            credentials = secret,
                        )
                    attempts.complete(attempt, linkedId)
                    linkedId
                },
            )
        deviceAuthorizationServiceLogger.atInfo {
            message = "Device authorization committed"
            payload = mapOf("attemptId" to attempt.id, "durationMs" to (System.nanoTime() - started) / 1_000_000)
        }
        return ConnectionAuthorization.Completed(
            id = attempt.id,
            provider = ServiceProvider.real_debrid,
            connectionId = connectionId,
            expiresAt = attempt.expiresAt,
        )
    }

    private fun authorize(attempt: ClaimedDeviceAuthorizationAttempt, state: Approved): Authorized {
        val tokens = oauth.authorize(state.credentials, state.device.deviceCode)
        val authorized =
            Authorized(state.device, state.credentials, tokens, clock.instant().plusSeconds(tokens.expiresIn))
        attempts.checkpoint(attempt, authorized)
        deviceAuthorizationServiceLogger.atInfo {
            message = "Device token checkpoint saved"
            payload = mapOf("attemptId" to attempt.id)
        }
        return authorized
    }

    private fun pendingView(attempt: DeviceAuthorizationAttempt, device: DeviceCode): ConnectionAuthorization.Pending =
        ConnectionAuthorization.Pending(
            id = attempt.id,
            provider = ServiceProvider.real_debrid,
            expiresAt = attempt.expiresAt,
            flow =
            DeviceCodeFlow(
                userCode = device.userCode,
                verificationUrl = device.verificationUrl,
                pollIntervalSeconds = attempt.interval,
            ),
        )

    private fun completedView(
        attempt: DeviceAuthorizationAttempt,
        connectionId: UUID,
    ): ConnectionAuthorization.Completed = ConnectionAuthorization.Completed(
        id = attempt.id,
        provider = ServiceProvider.real_debrid,
        connectionId = connectionId,
        expiresAt = attempt.expiresAt,
    )
}

// ===== DeviceAuthorizationState.kt =====
// Stable persisted stage names are independent of Kotlin class/package names.
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "stage")
@JsonSubTypes(
    JsonSubTypes.Type(value = DeviceAuthorizationState.AwaitingApproval::class, name = "awaiting_approval"),
    JsonSubTypes.Type(value = DeviceAuthorizationState.Approved::class, name = "approved"),
    JsonSubTypes.Type(value = DeviceAuthorizationState.Authorized::class, name = "authorized"),
)
sealed interface DeviceAuthorizationState {
    val device: DeviceCode

    class AwaitingApproval(override val device: DeviceCode) : DeviceAuthorizationState

    class Approved(
        override val device: DeviceCode,
        val credentials: DeviceCredentials,
    ) : DeviceAuthorizationState

    class Authorized(
        override val device: DeviceCode,
        val credentials: DeviceCredentials,
        val tokens: RealDebridTokens,
        val tokensExpireAt: Instant,
    ) : DeviceAuthorizationState
}

// ===== DeviceAuthorizationStateCodec.kt =====
@Component
class DeviceAuthorizationStateCodec(private val credentials: EncryptedJson) {
    fun decode(bytes: ByteArray, userId: UUID, attemptId: UUID): DeviceAuthorizationState = try {
        credentials.decrypt<DeviceAuthorizationState>(bytes, approvalContext(userId, attemptId))
    } catch (_: UnreadablePayloadException) {
        throw DeviceAuthorizationExpiredException("Authorization could not be read. Start again")
    }
}

fun approvalContext(userId: UUID, attemptId: UUID) = EncryptionContext("real-debrid:approval:$userId:$attemptId")

// ===== EncryptedJson.kt =====

/** Stable, non-secret purpose and identifiers authenticated alongside the ciphertext. */
@JvmInline
value class EncryptionContext(val value: String) {
    init {
        require(value.isNotBlank())
    }
}

class EncryptedJson internal constructor(
    private val aead: Aead,
    private val json: JsonMapper,
) {
    fun encrypt(value: Any, context: EncryptionContext): ByteArray =
        aead.encrypt(json.writeValueAsBytes(value), context.value.encodeToByteArray())

    inline fun <reified T : Any> decrypt(ciphertext: ByteArray, context: EncryptionContext): T =
        decrypt(ciphertext, context, typeOf<T>())

    @PublishedApi
    @OptIn(ExperimentalStdlibApi::class)
    internal fun <T : Any> decrypt(ciphertext: ByteArray, context: EncryptionContext, type: KType): T {
        val plaintext = try {
            aead.decrypt(ciphertext, context.value.encodeToByteArray())
        } catch (_: GeneralSecurityException) {
            throw UnreadablePayloadException()
        }

        // Jackson diagnostics may contain tokens or private URLs. Never attach them to the public failure.
        return try {
            json.readValue<T>(plaintext, json.typeFactory.constructType(type.javaType))
                ?: throw UnreadablePayloadException()
        } catch (_: JacksonException) {
            throw UnreadablePayloadException()
        }
    }
}

class UnreadablePayloadException : RuntimeException("Encrypted payload could not be read")

// ===== EntryIdentifier.kt =====
@Service
class EntryIdentifier internal constructor(
    private val chat: IdentificationChat,
    private val configured: IdentificationPolicy,
    private val repository: IdentificationRepository,
    private val mapper: JsonMapper,
    private val tmdb: TmdbClient,
    private val enrichment: MovieEnrichment,
    private val sourceDetails: SourceDetailsReader,
    private val metrics: MeterRegistry,
) {
    fun identify(
        command: IdentificationCommand,
        attempt: Int,
        deadline: Instant,
        checkpoint: () -> Unit,
    ): IdentificationOutcome {
        require(
            command.policy.model == configured.model &&
                command.policy.promptVersion == IDENTIFICATION_PROMPT_VERSION,
        ) { "Unsupported identification policy" }
        checkpoint()
        val entry = repository.begin(command, attempt, deadline) ?: return repository.completedOutcome(command)
        repository.tryReuse(entry)?.let { return record(it, "same_owner_hash") }
        val request = entry.command.scope.request
        val tools = IdentificationTools(
            mapper,
            tmdb,
            source = { mapper.valueToTree(sourceDetails.readDetails(request.connection, entry.sourceId)) },
            checkpoint = checkpoint,
        )
        chat.run(entry, tools)
        checkpoint()
        val decision = tools.decision ?: throw IdentificationRejectedException("Model did not identify or decline")
        return when (decision) {
            is Identification.Unresolved -> {
                record(repository.unresolved(entry, decision), "model", decision.category)
            }

            is Identification.Identified -> {
                repository.acceptIfCurrent(entry, decision)?.let { return record(it, "catalog") }
                val movie = tmdb.movie(decision.tmdbId)
                checkpoint()
                val supplemental = enrichment.byTmdb(movie.tmdbId)
                checkpoint()
                val contribution = movie.contribution(command.policy.metadataVersion)
                record(repository.accept(entry, decision, contribution, supplemental), "enrichment")
            }
        }
    }

    private fun record(
        outcome: IdentificationOutcome,
        path: String,
        reason: UnresolvedReason? = null,
    ): IdentificationOutcome {
        metrics
            .counter(
                "vault.identification.decisions",
                "outcome",
                outcome.name,
                "path",
                path,
                "reason",
                reason?.name ?: "NONE",
            ).increment()
        return outcome
    }
}

fun TmdbMovie.contribution(version: Int? = null) = MovieContribution(
    source = MetadataSource.TMDB,
    identifiers = listOfNotNull(ExternalMovieId.Tmdb(tmdbId), ExternalMovieId.imdbOrNull(imdbId)),
    metadata = MovieMetadata(
        title = title,
        year = releasedDate?.year,
        releasedDate = releasedDate,
        runtimeMinutes = runtimeMinutes,
        genres = genres,
        posterUrl = posterUrl,
        backdropUrl = backdropUrl,
        youtubeTrailerKey = youtubeTrailerKey,
    ),
    schemaVersion = version,
)

fun interface MovieEnrichment {
    fun byTmdb(id: Long): MovieContribution?
}

// ===== ExternalMovieId.kt =====
enum class MovieIdNamespace(val code: String) {
    TMDB("tmdb"),
    IMDB("imdb"),
    SIMKL("simkl"),
}

/** Only movie IDs belong here. TMDB series IDs have a different namespace. */
sealed class ExternalMovieId(
    val namespace: MovieIdNamespace,
    val value: String,
) {
    data class Tmdb(val id: Long) : ExternalMovieId(MovieIdNamespace.TMDB, id.toString()) {
        init {
            require(id > 0)
        }
    }

    data class Simkl(val id: Long) : ExternalMovieId(MovieIdNamespace.SIMKL, id.toString()) {
        init {
            require(id > 0)
        }
    }

    data class Imdb(val id: String) : ExternalMovieId(MovieIdNamespace.IMDB, id) {
        init {
            require(IMDB_TITLE.matches(id))
        }
    }

    companion object {
        private val IMDB_TITLE = Regex("tt[0-9]+")

        // Missing or malformed optional cross-references are never evidence for a merge.
        fun imdbOrNull(raw: String?): Imdb? = raw?.trim()?.takeIf(IMDB_TITLE::matches)?.let(::Imdb)
    }
}

sealed class MovieConflictException(message: String) : RuntimeException(message)

class MovieIdentityConflictException(namespace: String) :
    MovieConflictException("Conflicting $namespace movie identifiers")

class MovieWatchConflictException : MovieConflictException("Conflicting watch histories for the same account")

// ===== FailureClassifier.kt =====
enum class FailureCategory(val tag: String) {
    QUOTA_EXHAUSTED("quota_exhausted"),
    RATE_LIMITED("rate_limited"),
    AUTH_FAILED("auth_failed"),
    INVALID_REQUEST("invalid_request"),
    UPSTREAM_UNAVAILABLE("upstream_unavailable"),
    NETWORK_IO("network_io"),
    TRANSIENT("transient"),
    UNKNOWN("unknown"),
}

sealed interface FailureClassification {
    val type: String
    val category: FailureCategory
    val httpStatus: Int?

    data class Retryable(
        override val type: String,
        val retryAfter: Duration? = null,
        override val category: FailureCategory = FailureCategory.TRANSIENT,
        override val httpStatus: Int? = null,
    ) : FailureClassification

    data class NonRetryable(
        override val type: String,
        override val category: FailureCategory = FailureCategory.UNKNOWN,
        override val httpStatus: Int? = null,
    ) : FailureClassification
}

fun interface FailureClassifier {
    fun classify(error: Throwable, clock: Clock): FailureClassification?
}

// ===== GeminiClientProperties.kt =====
enum class GeminiServiceTier {
    STANDARD,
    FLEX,
}

@Validated
@ConfigurationProperties("app.gemini")
class GeminiClientProperties(
    val baseUrl: URI,
    @get:DurationMin(millis = 1)
    val requestTimeout: Duration,
    val serviceTier: GeminiServiceTier = GeminiServiceTier.STANDARD,
) {
    init {
        requireHttpBaseUri(baseUrl, "app.gemini.base-url")
        require(requestTimeout.toMillis() in 1..Int.MAX_VALUE.toLong()) {
            "app.gemini.request-timeout must be between 1ms and 2147483647ms"
        }
    }
}

// ===== GeminiConfiguration.kt =====
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(GoogleGenAiConnectionProperties::class, GeminiClientProperties::class)
class GeminiConfiguration {
    internal fun buildHttpOptions(
        connection: GoogleGenAiConnectionProperties,
        settings: GeminiClientProperties,
    ): HttpOptions {
        val builder =
            HttpOptions
                .builder()
                .timeout(settings.requestTimeout.toMillis().toInt())
                .retryOptions(HttpRetryOptions.builder().attempts(1).build())
        if (connection.isVertexAi) {
            if (settings.serviceTier == GeminiServiceTier.FLEX) {
                builder.headers(mapOf(VERTEX_SHARED_REQUEST_TYPE_HEADER to "flex"))
            }
        } else {
            builder.baseUrl(settings.baseUrl.toString())
        }
        return builder.build()
    }

    @Bean
    @Lazy
    fun googleGenAiClient(
        connection: GoogleGenAiConnectionProperties,
        settings: GeminiClientProperties,
        policy: IdentificationPolicy,
    ): Client {
        // Spring AI requests this bean only for the selected Google model; unused providers need no credentials.
        require(settings.requestTimeout < policy.heartbeatTimeout) {
            "Gemini request-timeout must be below the identification heartbeat-timeout"
        }
        val client =
            Client
                .builder()
                .clientOptions(
                    ClientOptions
                        .builder()
                        .customHttpClient(
                            OkHttpClient
                                .Builder()
                                .callTimeout(settings.requestTimeout)
                                .readTimeout(settings.requestTimeout)
                                .followRedirects(false)
                                .followSslRedirects(false)
                                .retryOnConnectionFailure(false)
                                .build(),
                        ).build(),
                )
        if (connection.isVertexAi) {
            require(!connection.projectId.isNullOrBlank()) {
                "spring.ai.google.genai.project-id must be configured for Vertex AI"
            }
            require(!connection.location.isNullOrBlank()) {
                "spring.ai.google.genai.location must be configured for Vertex AI"
            }
            client
                .vertexAI(true)
                .project(connection.projectId)
                .location(connection.location)
            connection.credentialsUri?.let { resource ->
                resource.inputStream.use { stream ->
                    client.credentials(GoogleCredentials.fromStream(stream))
                }
            }
        } else {
            require(!connection.apiKey.isNullOrBlank()) { "spring.ai.google.genai.api-key must be configured" }
            client
                .apiKey(connection.apiKey)
                .vertexAI(false)
        }
        return client.httpOptions(buildHttpOptions(connection, settings)).build()
    }

    internal companion object {
        const val VERTEX_SHARED_REQUEST_TYPE_HEADER = "X-Vertex-AI-LLM-Shared-Request-Type"
    }
}

// ===== HttpFailure.kt =====

/** Classify only after the provider has handled its specific errors, such as exhausted credit. */
fun classifyHttpFailure(
    error: Throwable,
    status: Int,
    retryAfter: Duration? = null,
    retryConflict: Boolean = false,
): FailureClassification {
    val type = error.javaClass.simpleName
    return when {
        status == 429 -> FailureClassification.Retryable(type, retryAfter, FailureCategory.RATE_LIMITED, status)

        status == 408 || (status == 409 && retryConflict) || status in 500..599 ->
            FailureClassification.Retryable(type, retryAfter, FailureCategory.UPSTREAM_UNAVAILABLE, status)

        status == 401 || status == 403 ->
            FailureClassification.NonRetryable(type, FailureCategory.AUTH_FAILED, status)

        else -> FailureClassification.NonRetryable(type, FailureCategory.INVALID_REQUEST, status)
    }
}

// ===== HttpPreconditions.kt =====
private val ALLOWED_HTTP_SCHEMES = setOf("http", "https")

/** Validates that [uri] is an absolute HTTP(S) base URL without embedded credentials, query, or fragment. */
fun requireHttpBaseUri(uri: URI, propertyName: String) {
    require(uri.isAbsolute && uri.scheme in ALLOWED_HTTP_SCHEMES && uri.host != null) {
        "$propertyName must be an absolute HTTP(S) URL"
    }
    require(uri.rawQuery == null && uri.rawFragment == null && uri.userInfo == null) {
        "$propertyName must not contain credentials, query parameters or fragments"
    }
}

// ===== Identification.kt =====
enum class UnresolvedReason { UNSUPPORTED_CONTENT, MULTIPLE_MOVIES, AMBIGUOUS, NO_MATCH }

/** A reported property of this copy. Unknown or contradictory evidence leaves it absent. */
enum class VideoResolution(val label: String) {
    SD("SD"),
    P480("480p"),
    P576("576p"),
    HD("720p"),
    FULL_HD("1080p"),
    QHD("1440p"),
    UHD("2160p"),
    UHD_8K("4320p"),
    ;

    companion object {
        fun reported(value: String?): VideoResolution? = when (val label = value?.trim()?.lowercase()) {
            "hd" -> HD
            "full hd", "fhd" -> FULL_HD
            "4k", "uhd" -> UHD
            "8k" -> UHD_8K
            else -> entries.firstOrNull { it.label.equals(label, ignoreCase = true) }
        }
    }
}

sealed interface Identification {
    data class Identified(
        val tmdbId: Long,
        val evidenceSummary: String,
        val resolution: VideoResolution?,
    ) : Identification {
        init {
            require(tmdbId > 0) { "Identified tmdbId must be positive" }
            require(evidenceSummary.isNotBlank()) { "Identified evidenceSummary must be nonblank" }
        }
    }

    data class Unresolved(
        val category: UnresolvedReason,
        val reason: String,
    ) : Identification {
        init {
            require(reason.isNotBlank()) { "Unresolved reason must be nonblank" }
        }
    }
}

// ===== IdentificationActivities.kt =====
private val identificationActivitiesLogger = KotlinLogging.logger("vault.medialibrary.IdentificationActivities")

@ActivityInterface
interface IdentificationActivities {
    fun select(scope: ScanScope, after: UUID?, limit: Int, identificationVersion: Int): List<UUID>

    fun recordFailure(command: IdentificationCommand): IdentificationOutcome

    fun identify(command: IdentificationCommand): IdentificationOutcome
}

@Component("identificationActivities")
internal class IdentificationActivitiesImpl(
    private val repository: IdentificationRepository,
    private val queries: IdentificationQueries,
    private val identifier: EntryIdentifier,
    private val clock: Clock,
) : IdentificationActivities {
    override fun select(scope: ScanScope, after: UUID?, limit: Int, identificationVersion: Int): List<UUID> {
        require(limit in 1..100)
        return queries.select(scope, after, limit, identificationVersion)
    }

    override fun recordFailure(command: IdentificationCommand): IdentificationOutcome =
        repository.recordFailure(command)

    override fun identify(command: IdentificationCommand): IdentificationOutcome {
        val context = Activity.getExecutionContext()
        val info = context.info
        val deadline = info.effectiveDeadline()
        val result =
            identifier.identify(command, info.attempt, deadline) {
                context.heartbeat("identifying")
                check(clock.instant().isBefore(deadline)) { "Identification deadline exceeded" }
            }
        identificationActivitiesLogger.atInfo {
            message = "Entry identification finished"
            payload = mapOf("entryId" to command.entryId, "outcome" to result, "attempt" to info.attempt)
        }
        return result
    }
}

// ===== IdentificationChat.kt =====
private val identificationChatLogger = KotlinLogging.logger("vault.medialibrary.IdentificationChat")

/** Spring-managed client configuration is shared; each invocation's tools, limits and conversation are isolated. */
@Component
class IdentificationChat(
    private val clients: ChatClient.Builder,
    private val advisors: ToolCallingAdvisor.Builder<*>,
    private val observations: ObservationRegistry,
    private val mapper: JsonMapper,
    private val validators: List<ModelResponseValidator> = listOf(PortableModelResponseValidator()),
    private val clock: Clock,
) {
    private val prompt = ClassPathResource("identification/system-prompt.txt").getContentAsString(Charsets.UTF_8)

    fun run(entry: EntrySnapshot, tools: IdentificationTools) {
        val usage = IdentificationUsageAccumulator()
        val manager =
            DefaultToolCallingManager
                .builder()
                .observationRegistry(observations)
                .maxTotalToolCalls(entry.command.policy.toolCallLimit)
                .build()
        val advisor =
            advisors
                .copy()
                .toolCallingManager(manager)
                .toolExecutionEligibilityChecker { response ->
                    usage.record(response.metadata.usage)
                    validators.forEach { it.validate(response) }
                    response.hasToolCalls()
                }.build()
        val response =
            try {
                clients
                    .clone()
                    .defaultAdvisors(advisor)
                    .build()
                    .prompt()
                    .system(prompt)
                    .user(
                        mapper.writeValueAsString(
                            mapOf(
                                "entry_name" to entry.name,
                                "size_bytes" to entry.sizeBytes,
                                "current_time_utc" to clock.instant().toString(),
                                "prompt_version" to entry.command.policy.promptVersion,
                            ),
                        ),
                    ).tools(tools.callbacks())
                    .call()
                    .chatResponse()
            } finally {
                if (usage.turns > 0) {
                    identificationChatLogger.atInfo {
                        message = "Identification LLM usage"
                        payload = usage.toLogPayload(entry)
                    }
                }
            }
        if (response
                ?.result
                ?.metadata
                ?.finishReason == ToolCallLimitExceededException.FINISH_REASON
        ) {
            throw IdentificationRejectedException("Model exceeded the tool-call limit")
        }
    }
}

// ===== IdentificationConfigurationValidator.kt =====

/** Raised at startup when the active AI provider configuration cannot execute safely at runtime. */
class IdentificationConfigurationException(
    message: String,
    val action: String,
) : IllegalStateException(message)

/** Renders actionable startup failure diagnostics instead of a raw Spring bean creation stack trace. */
class IdentificationConfigurationFailureAnalyzer : AbstractFailureAnalyzer<IdentificationConfigurationException>() {
    override fun analyze(rootFailure: Throwable, cause: IdentificationConfigurationException): FailureAnalysis =
        FailureAnalysis(cause.message ?: "Invalid identification AI configuration", cause.action, cause)
}

/** Validate the selected provider against Temporal's deadlines and Spring AI model constraints at startup. */
@Component
@EnableConfigurationProperties(
    OpenAiCommonProperties::class,
    OpenAiResponsesChatProperties::class,
    GoogleGenAiConnectionProperties::class,
    GoogleGenAiChatProperties::class,
    GeminiClientProperties::class,
)
class IdentificationConfigurationValidator(
    private val policy: IdentificationPolicy,
    private val openai: OpenAiCommonProperties,
    private val responses: OpenAiResponsesChatProperties,
    private val googleConnection: GoogleGenAiConnectionProperties,
    private val googleChat: GoogleGenAiChatProperties,
    private val gemini: GeminiClientProperties,
    @Value("\${spring.ai.model.chat}")
    private val provider: String,
) : InitializingBean {
    override fun afterPropertiesSet() {
        if (policy.promptVersion != IDENTIFICATION_PROMPT_VERSION) {
            throw IdentificationConfigurationException(
                message = "app.identification.prompt-version must match $IDENTIFICATION_PROMPT_VERSION",
                action = "Set IDENTIFICATION_PROMPT_VERSION=$IDENTIFICATION_PROMPT_VERSION or remove the override.",
            )
        }
        when (provider) {
            "openai" -> validateOpenAi()

            "google-genai" -> validateGoogleGenAi()

            else -> throw IdentificationConfigurationException(
                message = "spring.ai.model.chat must be openai or google-genai",
                action = "Set APP_AI_PROVIDER to an installed chat provider.",
            )
        }
    }

    private fun validateOpenAi() {
        if (policy.model.substringAfterLast('/').startsWith("gemini-", ignoreCase = true)) {
            throw IdentificationConfigurationException(
                message = "A Gemini identification model cannot be used with the OpenAI provider",
                action = "Change IDENTIFICATION_MODEL or select APP_AI_PROVIDER=google-genai.",
            )
        }
        val connection = resolveCommonProperties(openai, responses)
        if (connection.apiKey.isNullOrBlank()) {
            throw IdentificationConfigurationException(
                message = "spring.ai.openai.api-key must be configured when spring.ai.model.chat=openai",
                action = "Set OPENAI_API_KEY or switch APP_AI_PROVIDER=google-genai.",
            )
        }
        if (connection.timeout.isNegative || connection.timeout.isZero ||
            connection.timeout >= policy.heartbeatTimeout
        ) {
            throw IdentificationConfigurationException(
                message =
                "OpenAI timeout (${connection.timeout}) must be positive and below the " +
                    "identification heartbeat-timeout (${policy.heartbeatTimeout})",
                action = "Lower OPENAI_TIMEOUT below IDENTIFICATION_HEARTBEAT_TIMEOUT.",
            )
        }
        if (connection.maxRetries != 0) {
            throw IdentificationConfigurationException(
                message = "OpenAI max-retries must be zero; Temporal owns retries",
                action = "Set spring.ai.openai.max-retries=0.",
            )
        }
    }

    private fun validateGoogleGenAi() {
        if (gemini.requestTimeout >= policy.heartbeatTimeout) {
            throw IdentificationConfigurationException(
                message =
                "Gemini request-timeout (${gemini.requestTimeout}) must be below the " +
                    "identification heartbeat-timeout (${policy.heartbeatTimeout})",
                action = "Lower GEMINI_REQUEST_TIMEOUT below IDENTIFICATION_HEARTBEAT_TIMEOUT.",
            )
        }
        if (policy.model.substringAfterLast('/').startsWith("gpt-", ignoreCase = true)) {
            throw IdentificationConfigurationException(
                message = "A GPT identification model cannot be used with the Gemini provider",
                action = "Set IDENTIFICATION_MODEL to a Gemini model or select APP_AI_PROVIDER=openai.",
            )
        }
        if (googleConnection.isVertexAi) {
            if (googleConnection.projectId.isNullOrBlank()) {
                throw IdentificationConfigurationException(
                    message = "spring.ai.google.genai.project-id must be configured when vertex-ai=true",
                    action = "Set GOOGLE_CLOUD_PROJECT (or disable vertex-ai and configure GEMINI_API_KEY).",
                )
            }
            if (googleConnection.location.isNullOrBlank()) {
                throw IdentificationConfigurationException(
                    message = "spring.ai.google.genai.location must be configured when vertex-ai=true",
                    action = "Set VERTEX_AI_LOCATION (e.g. global for Gemini 3.x models).",
                )
            }
            if (gemini.serviceTier == GeminiServiceTier.FLEX &&
                !googleConnection.location.equals("global", ignoreCase = true)
            ) {
                throw IdentificationConfigurationException(
                    message = "Vertex AI Flex PayGo requires spring.ai.google.genai.location=global",
                    action = "Set VERTEX_AI_LOCATION=global or switch GEMINI_SERVICE_TIER=standard.",
                )
            }
        } else {
            if (gemini.serviceTier == GeminiServiceTier.FLEX) {
                throw IdentificationConfigurationException(
                    message = "app.gemini.service-tier=flex is only supported with Vertex AI (vertex-ai=true)",
                    action =
                    "Enable GEMINI_VERTEX_AI=true with VERTEX_AI_LOCATION=global, or " +
                        "set GEMINI_SERVICE_TIER=standard.",
                )
            }
            if (googleConnection.apiKey.isNullOrBlank()) {
                throw IdentificationConfigurationException(
                    message = "spring.ai.google.genai.api-key must be configured when vertex-ai=false",
                    action = "Set GEMINI_API_KEY or enable GEMINI_VERTEX_AI=true.",
                )
            }
        }

        val options = googleChat.toOptions()
        val model = options.model.trim()
        if (model.isBlank()) {
            throw IdentificationConfigurationException(
                message =
                "spring.ai.google.genai.chat.model must be configured when " +
                    "spring.ai.model.chat=google-genai",
                action = "Set IDENTIFICATION_MODEL (e.g. gemini-3.8-flash).",
            )
        }
        if (options.thinkingLevel != null && !supportsThinkingLevel(model)) {
            throw IdentificationConfigurationException(
                message =
                "Model '$model' does not support " +
                    "spring.ai.google.genai.chat.thinking-level=${options.thinkingLevel}",
                action =
                "Use a Gemini 3.x model (e.g. IDENTIFICATION_MODEL=gemini-3.8-flash) or " +
                    "unset GEMINI_THINKING_LEVEL (Gemini 2.5 uses thinking-budget instead).",
            )
        }
    }

    private fun supportsThinkingLevel(model: String): Boolean {
        val normalized = model.lowercase().substringAfterLast('/')
        return normalized.startsWith("gemini-3")
    }
}

// ===== IdentificationContracts.kt =====
const val IDENTIFICATION_PROMPT_VERSION = "entry-identification-v5"

data class IdentificationCommand
@JsonCreator
constructor(
    @param:JsonProperty("scope")
    val scope: ScanScope,
    @param:JsonProperty("entryId")
    val entryId: UUID,
    @param:JsonProperty("policy")
    val policy: IdentificationPolicy,
)

data class EntrySnapshot(
    val command: IdentificationCommand,
    val sourceId: String,
    val name: String,
    val hash: String,
    val sizeBytes: Long,
    val leaseId: UUID,
    val deadline: Instant,
)

enum class IdentificationOutcome { IDENTIFIED, UNRESOLVED, FAILED, SKIPPED }

class IdentificationRejectedException(message: String) : RuntimeException(message)

class IdentificationWriteRejectedException : RuntimeException("Identification no longer has write permission")

// ===== IdentificationPolicy.kt =====
@ConfigurationProperties("app.identification")
data class IdentificationPolicy
@JsonCreator
constructor(
    @param:JsonProperty("model")
    val model: String,
    @param:JsonProperty("promptVersion")
    val promptVersion: String,
    @param:JsonProperty("batchSize")
    val batchSize: Int,
    @param:JsonProperty("concurrency")
    val concurrency: Int,
    @param:JsonProperty("toolCallLimit")
    val toolCallLimit: Int,
    @param:JsonProperty("attemptTimeout")
    val attemptTimeout: Duration,
    @param:JsonProperty("totalTimeout")
    val totalTimeout: Duration,
    @param:JsonProperty("heartbeatTimeout")
    val heartbeatTimeout: Duration,
    @param:JsonProperty("maxAttempts")
    val maxAttempts: Int,
    @param:JsonProperty("identificationVersion")
    val identificationVersion: Int = 1,
    @param:JsonProperty("metadataVersion")
    val metadataVersion: Int = 1,
) {
    init {
        require(model.isNotBlank() && promptVersion.isNotBlank()) {
            "Identification model and prompt-version must be nonblank"
        }
        require(batchSize in 1..100) { "Identification batch-size must be in 1..100" }
        require(concurrency in 1..16) { "Identification concurrency must be in 1..16" }
        require(toolCallLimit in 1..100) { "Identification tool-call-limit must be in 1..100" }
        require(maxAttempts > 0) { "Identification max-attempts must be positive" }
        require(identificationVersion > 0) { "Identification version must be positive" }
        require(metadataVersion > 0) { "Metadata version must be positive" }
        require(attemptTimeout >= Duration.ofSeconds(30) && totalTimeout >= attemptTimeout) {
            "Identification attempt-timeout must be at least 30s and no longer than total-timeout"
        }
        require(heartbeatTimeout > Duration.ofSeconds(60) && heartbeatTimeout < attemptTimeout) {
            "Identification heartbeat-timeout must be above 60s and below attempt-timeout"
        }
    }
}

// ===== IdentificationQueries.kt =====
data class CachedHashIdentification(
    val mediaId: UUID,
    val model: String,
    val promptVersion: String,
)

private val INFO_HASH_PATTERN = Regex("^[a-f0-9]{40}$")
private val DEGENERATE_HASHES =
    setOf(
        "da39a3ee5e6b4b0d3255bfef95601890afd80709", // sha1("")
        "0".repeat(40),
    )

internal fun unresolvedAt(version: Int) = IDENTIFICATION_OBSERVATION.STATUS
    .eq(ObservationStatus.UNRESOLVED.name)
    .and(IDENTIFICATION_OBSERVATION.IDENTIFICATION_VERSION.ge(version))

@Repository
class IdentificationQueries(private val dsl: DSLContext) {
    fun select(scope: ScanScope, after: UUID?, limit: Int, identificationVersion: Int = 1): List<UUID> = dsl
        .select(INVENTORY_ENTRY.ID)
        .from(publishedEntries(scope.request.userId))
        .where(INVENTORY_ENTRY.ACCOUNT_ID.eq(scope.request.connectionId))
        .and(LINKED_ACCOUNT.AUTHORIZATION_GENERATION.eq(scope.request.authorizationGeneration))
        .and(INVENTORY_SYNC.COMPLETED_EPOCH.eq(scope.epoch))
        .and(after?.let(INVENTORY_ENTRY.ID::gt) ?: trueCondition())
        .andNotExists(
            dsl
                .selectOne()
                .from(IDENTIFICATION_OBSERVATION)
                .where(IDENTIFICATION_OBSERVATION.ENTRY_ID.eq(INVENTORY_ENTRY.ID))
                .and(unresolvedAt(identificationVersion)),
        ).andNotExists(
            dsl
                .selectOne()
                .from(ENTRY_IDENTIFICATION)
                .where(ENTRY_IDENTIFICATION.ENTRY_ID.eq(INVENTORY_ENTRY.ID))
                .and(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION.ge(identificationVersion)),
        ).orderBy(INVENTORY_ENTRY.ID)
        .limit(limit)
        .fetch(INVENTORY_ENTRY.ID)
        .filterNotNull()

    /** Only independent, visible decisions in the same user's library can support reuse. */
    fun findAcceptedByHash(userId: UUID, hash: String, minIdentificationVersion: Int): CachedHashIdentification? {
        val normalized = hash.trim().lowercase()
        if (!INFO_HASH_PATTERN.matches(normalized) || normalized in DEGENERATE_HASHES) {
            return null
        }
        return dsl
            .select(ENTRY_IDENTIFICATION.MEDIA_ID, ENTRY_IDENTIFICATION.MODEL, ENTRY_IDENTIFICATION.PROMPT_VERSION)
            .distinctOn(ENTRY_IDENTIFICATION.MEDIA_ID)
            .from(identifiedCopies(userId))
            .where(lower(INVENTORY_ENTRY.HASH).eq(normalized))
            .and(ENTRY_IDENTIFICATION.REUSED.isFalse)
            .and(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION.ge(minIdentificationVersion))
            .orderBy(
                ENTRY_IDENTIFICATION.MEDIA_ID,
                ENTRY_IDENTIFICATION.ACCEPTED_AT.desc(),
                ENTRY_IDENTIFICATION.ENTRY_ID,
            ).limit(2)
            .fetch {
                CachedHashIdentification(
                    requireNotNull(it.value1()),
                    requireNotNull(it.value2()),
                    requireNotNull(it.value3()),
                )
            }.singleOrNull()
    }
}

// ===== IdentificationRepository.kt =====
internal enum class ObservationStatus { IN_PROGRESS, UNRESOLVED, FAILED }

@Repository
class IdentificationRepository(
    private val dsl: DSLContext,
    private val movieCatalog: MovieCatalog,
    private val queries: IdentificationQueries,
) {
    @Transactional
    fun begin(command: IdentificationCommand, attempt: Int, deadline: Instant): EntrySnapshot? {
        val entry = entry(command) ?: return null
        if (terminalOutcome(command) != null) {
            return null
        }
        if (!deadline.isAfter(dsl.databaseNow())) {
            throw IdentificationWriteRejectedException()
        }
        val id =
            dsl
                .insertInto(IDENTIFICATION_LEASE)
                .set(IDENTIFICATION_LEASE.ENTRY_ID, entry.id)
                .set(IDENTIFICATION_LEASE.SCAN_EPOCH, command.scope.epoch)
                .set(IDENTIFICATION_LEASE.ATTEMPT, attempt)
                .set(IDENTIFICATION_LEASE.DEADLINE, deadline.atOffset(UTC))
                .onConflict(IDENTIFICATION_LEASE.ENTRY_ID)
                .doUpdate()
                .set(IDENTIFICATION_LEASE.SCAN_EPOCH, command.scope.epoch)
                .set(IDENTIFICATION_LEASE.ATTEMPT, attempt)
                .set(IDENTIFICATION_LEASE.ID, field("uuidv7()", UUID::class.java))
                .set(IDENTIFICATION_LEASE.DEADLINE, deadline.atOffset(UTC))
                .where(
                    IDENTIFICATION_LEASE.SCAN_EPOCH.lt(command.scope.epoch).or(
                        IDENTIFICATION_LEASE.SCAN_EPOCH
                            .eq(command.scope.epoch)
                            .and(IDENTIFICATION_LEASE.ATTEMPT.le(attempt)),
                    ),
                ).returningResult(IDENTIFICATION_LEASE.ID)
                .fetchOne(IDENTIFICATION_LEASE.ID) ?: throw IdentificationWriteRejectedException()
        observe(command, ObservationStatus.IN_PROGRESS, null)
        return EntrySnapshot(
            command = command,
            sourceId = entry.sourceId!!,
            name = entry.name!!,
            hash = entry.hash!!,
            sizeBytes = entry.sizeBytes!!,
            leaseId = id,
            deadline = deadline,
        )
    }

    @Transactional
    fun acceptIfCurrent(snapshot: EntrySnapshot, result: Identification.Identified): IdentificationOutcome? =
        acceptWithMovie(snapshot, result) {
            movieCatalog.currentTmdbMovie(ExternalMovieId.Tmdb(result.tmdbId), snapshot.command.policy.metadataVersion)
        }

    @Transactional
    fun accept(
        snapshot: EntrySnapshot,
        result: Identification.Identified,
        movie: MovieContribution,
        supplemental: MovieContribution? = null,
    ): IdentificationOutcome = requireNotNull(
        acceptWithMovie(snapshot, result) {
            require(movie.source == MetadataSource.TMDB && ExternalMovieId.Tmdb(result.tmdbId) in movie.identifiers)
            movieCatalog.contributeIdentified(movie, supplemental)
        },
    )

    private fun acceptWithMovie(
        snapshot: EntrySnapshot,
        result: Identification.Identified,
        resolve: () -> UUID?,
    ): IdentificationOutcome? {
        if (!canPublish(snapshot)) {
            return IdentificationOutcome.SKIPPED
        }
        val mediaId = resolve() ?: return null
        return saveAcceptance(
            snapshot,
            mediaId,
            snapshot.command.policy.model,
            snapshot.command.policy.promptVersion,
            result.evidenceSummary,
            result.resolution?.label,
            reused = false,
        )
    }

    @Transactional
    fun tryReuse(snapshot: EntrySnapshot): IdentificationOutcome? {
        if (!canPublish(snapshot)) {
            return IdentificationOutcome.SKIPPED
        }
        val cached =
            queries.findAcceptedByHash(
                snapshot.command.scope.request.userId,
                snapshot.hash,
                snapshot.command.policy.identificationVersion,
            )
                ?: return null
        return saveAcceptance(
            snapshot,
            cached.mediaId,
            cached.model,
            cached.promptVersion,
            "Matched by same-owner info hash",
            null,
            reused = true,
        )
    }

    private fun saveAcceptance(
        snapshot: EntrySnapshot,
        mediaId: UUID,
        model: String,
        promptVersion: String,
        evidence: String,
        resolution: String?,
        reused: Boolean,
    ): IdentificationOutcome {
        val targetVersion = snapshot.command.policy.identificationVersion
        dsl
            .insertInto(ENTRY_IDENTIFICATION)
            .set(ENTRY_IDENTIFICATION.ENTRY_ID, snapshot.command.entryId)
            .set(ENTRY_IDENTIFICATION.MEDIA_ID, mediaId)
            .set(ENTRY_IDENTIFICATION.SCAN_EPOCH, snapshot.command.scope.epoch)
            .set(ENTRY_IDENTIFICATION.MODEL, model)
            .set(ENTRY_IDENTIFICATION.PROMPT_VERSION, promptVersion)
            .set(ENTRY_IDENTIFICATION.EVIDENCE_SUMMARY, evidence)
            .set(ENTRY_IDENTIFICATION.VIDEO_RESOLUTION, resolution)
            .set(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION, targetVersion)
            .set(ENTRY_IDENTIFICATION.REUSED, reused)
            .onConflict(ENTRY_IDENTIFICATION.ENTRY_ID)
            .doUpdate()
            .set(ENTRY_IDENTIFICATION.ACCEPTED_AT, currentOffsetDateTime())
            .set(ENTRY_IDENTIFICATION.MEDIA_ID, excluded(ENTRY_IDENTIFICATION.MEDIA_ID))
            .set(ENTRY_IDENTIFICATION.SCAN_EPOCH, excluded(ENTRY_IDENTIFICATION.SCAN_EPOCH))
            .set(ENTRY_IDENTIFICATION.MODEL, excluded(ENTRY_IDENTIFICATION.MODEL))
            .set(ENTRY_IDENTIFICATION.PROMPT_VERSION, excluded(ENTRY_IDENTIFICATION.PROMPT_VERSION))
            .set(ENTRY_IDENTIFICATION.EVIDENCE_SUMMARY, excluded(ENTRY_IDENTIFICATION.EVIDENCE_SUMMARY))
            .set(ENTRY_IDENTIFICATION.VIDEO_RESOLUTION, excluded(ENTRY_IDENTIFICATION.VIDEO_RESOLUTION))
            .set(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION, excluded(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION))
            .set(ENTRY_IDENTIFICATION.REUSED, excluded(ENTRY_IDENTIFICATION.REUSED))
            .where(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION.lt(targetVersion))
            .execute()
        dsl
            .deleteFrom(IDENTIFICATION_OBSERVATION)
            .where(IDENTIFICATION_OBSERVATION.ENTRY_ID.eq(snapshot.command.entryId))
            .execute()
        finishLease(snapshot)
        return IdentificationOutcome.IDENTIFIED
    }

    @Transactional
    fun completedOutcome(command: IdentificationCommand): IdentificationOutcome {
        entry(command) ?: return IdentificationOutcome.SKIPPED
        return terminalOutcome(command) ?: IdentificationOutcome.SKIPPED
    }

    @Transactional
    fun unresolved(snapshot: EntrySnapshot, decision: Identification.Unresolved): IdentificationOutcome {
        if (!canPublish(snapshot)) {
            return IdentificationOutcome.SKIPPED
        }
        observe(snapshot.command, ObservationStatus.UNRESOLVED, decision.reason, decision.category)
        finishLease(snapshot)
        return IdentificationOutcome.UNRESOLVED
    }

    @Transactional
    fun recordFailure(command: IdentificationCommand): IdentificationOutcome {
        entry(command) ?: return IdentificationOutcome.SKIPPED
        terminalOutcome(command)?.let { return it }
        // Never persist upstream exception messages, URLs, tokens or response bodies.
        observe(
            command,
            ObservationStatus.FAILED,
            "Identification failed after processing attempts were exhausted or rejected",
        )
        dsl.deleteFrom(IDENTIFICATION_LEASE).where(IDENTIFICATION_LEASE.ENTRY_ID.eq(command.entryId)).execute()
        return IdentificationOutcome.FAILED
    }

    private fun terminalOutcome(command: IdentificationCommand): IdentificationOutcome? {
        val existing =
            dsl
                .select(ENTRY_IDENTIFICATION.SCAN_EPOCH, ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION)
                .from(ENTRY_IDENTIFICATION)
                .where(ENTRY_IDENTIFICATION.ENTRY_ID.eq(command.entryId))
                .fetchOne()
        if (existing != null) {
            val version = requireNotNull(existing[ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION])
            if (version >= command.policy.identificationVersion) {
                return if (existing[ENTRY_IDENTIFICATION.SCAN_EPOCH] == command.scope.epoch) {
                    IdentificationOutcome.IDENTIFIED
                } else {
                    IdentificationOutcome.SKIPPED
                }
            }
        }
        val observation = IDENTIFICATION_OBSERVATION
        val epoch = dsl
            .select(observation.SCAN_EPOCH)
            .from(observation)
            .where(observation.ENTRY_ID.eq(command.entryId))
            .and(unresolvedAt(command.policy.identificationVersion))
            .fetchOne(observation.SCAN_EPOCH) ?: return null
        return if (epoch == command.scope.epoch) {
            IdentificationOutcome.UNRESOLVED
        } else {
            IdentificationOutcome.SKIPPED
        }
    }

    private fun canPublish(snapshot: EntrySnapshot): Boolean {
        val entry = entry(snapshot.command) ?: return false
        if (hasAcceptedIdentification(snapshot.command.entryId, snapshot.command.policy.identificationVersion)) {
            return false
        }
        val lease = IDENTIFICATION_LEASE
        val active = dsl
            .select(lease.ID)
            .from(lease)
            .where(lease.ENTRY_ID.eq(entry.id))
            .and(lease.ID.eq(snapshot.leaseId))
            .and(lease.DEADLINE.gt(databaseTimestamp()))
            .forUpdate()
            .fetchOne()
        if (active == null ||
            entry.sourceId != snapshot.sourceId || entry.name != snapshot.name || entry.hash != snapshot.hash ||
            entry.sizeBytes != snapshot.sizeBytes
        ) {
            throw IdentificationWriteRejectedException()
        }
        return true
    }

    private fun observe(
        command: IdentificationCommand,
        status: ObservationStatus,
        reason: String?,
        category: UnresolvedReason? = null,
    ) {
        val observation = IDENTIFICATION_OBSERVATION
        val fields = mapOf(
            observation.SCAN_EPOCH to command.scope.epoch,
            observation.AUTHORIZATION_GENERATION to command.scope.request.authorizationGeneration,
            observation.STATUS to status.name,
            observation.REASON to reason,
            observation.UNRESOLVED_REASON to category?.name,
            observation.IDENTIFICATION_VERSION to command.policy.identificationVersion,
            observation.MODEL to command.policy.model,
            observation.PROMPT_VERSION to command.policy.promptVersion,
            observation.OBSERVED_AT to currentOffsetDateTime(),
        )
        dsl
            .insertInto(observation)
            .set(observation.ENTRY_ID, command.entryId)
            .set(fields)
            .onConflict(observation.ENTRY_ID)
            .doUpdate()
            .set(fields)
            .execute()
    }

    // Catalog locks can outlast the lease. Rejecting here also rolls back the movie contribution.
    private fun finishLease(snapshot: EntrySnapshot) {
        val lease = IDENTIFICATION_LEASE
        val deleted = dsl
            .deleteFrom(lease)
            .where(lease.ENTRY_ID.eq(snapshot.command.entryId))
            .and(lease.ID.eq(snapshot.leaseId))
            .and(lease.DEADLINE.gt(databaseTimestamp()))
            .execute()
        if (deleted != 1) {
            throw IdentificationWriteRejectedException()
        }
    }

    private fun entry(command: IdentificationCommand): InventoryEntryRecord? {
        val request = command.scope.request
        // Keep the scan writer's lock order. Different entries can share the same grant and publication.
        dsl
            .select(LINKED_ACCOUNT.ID)
            .from(LINKED_ACCOUNT)
            .where(LINKED_ACCOUNT.ID.eq(request.connectionId))
            .and(LINKED_ACCOUNT.USER_ID.eq(request.userId))
            .and(LINKED_ACCOUNT.AUTHORIZATION_GENERATION.eq(request.authorizationGeneration))
            .forShare()
            .fetchOne() ?: throw IdentificationWriteRejectedException()
        val scan = INVENTORY_SYNC
        dsl
            .select(scan.COMPLETED_EPOCH)
            .from(scan)
            .where(scan.ACCOUNT_ID.eq(request.connectionId))
            .and(scan.SCAN_EPOCH.eq(command.scope.epoch))
            .and(scan.COMPLETED_EPOCH.eq(command.scope.epoch))
            .and(scan.SCAN_COMPLETED.isTrue)
            .and(scan.SCAN_OPEN.isFalse)
            .forShare()
            .fetchOne() ?: throw IdentificationWriteRejectedException()
        return dsl
            .selectFrom(INVENTORY_ENTRY)
            .where(
                INVENTORY_ENTRY.ID
                    .eq(command.entryId)
                    .and(INVENTORY_ENTRY.ACCOUNT_ID.eq(request.connectionId))
                    .and(INVENTORY_ENTRY.LAST_SEEN_EPOCH.eq(command.scope.epoch)),
            ).forUpdate()
            .fetchOne()
    }

    private fun hasAcceptedIdentification(entryId: UUID, identificationVersion: Int): Boolean = dsl.fetchExists(
        ENTRY_IDENTIFICATION,
        ENTRY_IDENTIFICATION.ENTRY_ID
            .eq(entryId)
            .and(ENTRY_IDENTIFICATION.IDENTIFICATION_VERSION.ge(identificationVersion)),
    )
}

// ===== IdentificationTools.kt =====

/** Each conversation owns its candidates, inspections and terminal decision. */
class IdentificationTools(
    private val mapper: JsonMapper,
    private val tmdb: TmdbClient,
    source: () -> JsonNode,
    private val checkpoint: () -> Unit,
) {
    private val details by lazy(source)
    private val candidates = mutableSetOf<Long>()
    private val yearlessCandidates = mutableSetOf<Long>()
    private val inspections = mutableMapOf<Long, JsonNode>()
    var decision: Identification? = null
        private set

    fun callbacks(): List<ToolCallback> = ToolCallbacks.from(this).map(::guarded)

    @Tool(
        name = "tmdb_search_movie",
        description = "Search movies by original, translated or alternative title. Omit year first.",
    )
    fun searchMovies(query: String, page: Int? = null, year: String? = null): JsonNode =
        movies(tmdb.searchMovies(query, page, year), year == null, mixed = false)

    @Tool(name = "tmdb_search_tv", description = "Check television candidates for disambiguation only.")
    fun searchTv(query: String, page: Int? = null): JsonNode =
        TmdbResponseProjector.projectSearch(mapper, tmdb.searchTv(query, page))

    @Tool(name = "tmdb_search_multi", description = "Search movies, TV and people. Only movies can be identified.")
    fun searchMulti(query: String, page: Int? = null): JsonNode =
        movies(tmdb.searchMulti(query, page), yearless = true, mixed = true)

    private fun movies(raw: JsonNode, yearless: Boolean, mixed: Boolean): JsonNode {
        val projected = TmdbResponseProjector.projectSearch(mapper, raw)
        for (candidate in projected.path("results")) {
            if (mixed && candidate.path("media_type").asString("") != "movie") {
                continue
            }
            val id = candidate.path("id").asLong()
            candidates.add(id)
            if (yearless) {
                yearlessCandidates.add(id)
            }
        }
        return projected
    }

    @Tool(
        name = "tmdb_movie_details",
        description = "Inspect a searched movie's cast, titles, directors and release evidence.",
    )
    fun movieDetails(tmdbId: Long): JsonNode {
        require(tmdbId in candidates) { "Inspect a movie returned by search in this attempt" }
        return inspections.getOrPut(tmdbId) {
            TmdbResponseProjector.projectMovieDetails(mapper, tmdb.movieEvidence(tmdbId))
        }
    }

    @Tool(
        name = "source_details",
        description = "Inspect this entry's original names, file paths and sizes; no measured duration.",
    )
    fun sourceDetails(): JsonNode = details

    @Tool(
        name = "identify_media",
        description = "Finish with one grounded movie identity and a concise factual evidence summary.",
        returnDirect = true,
    )
    fun identifyMedia(
        @ToolParam(description = "Movie ID returned by TMDB search and inspected in this attempt")
        tmdbId: Long,
        @ToolParam(description = "Concise decisive facts, without private reasoning")
        evidenceSummary: String,
        @ToolParam(description = "Resolution supported by source evidence; omit when unknown", required = false)
        videoResolution: String?,
    ): Map<String, Boolean> {
        require(tmdbId in yearlessCandidates && tmdbId in inspections) {
            "First search without a year, then inspect the returned movie's details"
        }
        require(evidenceSummary.isNotBlank()) { "Supply factual evidence" }
        decision = Identification.Identified(tmdbId, evidenceSummary, VideoResolution.reported(videoResolution))
        return mapOf("decisionRecorded" to true)
    }

    @Tool(
        name = "report_unresolved",
        description = "Finish without an association when evidence is insufficient or unsupported.",
        returnDirect = true,
    )
    fun reportUnresolved(
        @ToolParam(description = "Select the factual reason for declining")
        category: UnresolvedReason,
        @ToolParam(description = "Why the evidence cannot establish one supported work")
        reason: String,
    ): Map<String, Boolean> {
        require(reason.isNotBlank()) { "Supply a reason" }
        decision = Identification.Unresolved(category, reason)
        return mapOf("decisionRecorded" to true)
    }

    /** Native callbacks own conversion; this boundary owns schema, attempt and infrastructure-failure rules. */
    private fun guarded(delegate: ToolCallback): ToolCallback {
        val definition = delegate.toolDefinition
        val validator = schemas.computeIfAbsent(definition.inputSchema()) { registry.getSchema(mapper.readTree(it)) }
        return object : ToolCallback {
            override fun getToolDefinition() = definition

            override fun getToolMetadata() = delegate.toolMetadata

            override fun call(toolInput: String): String = call(toolInput, null)

            override fun call(toolInput: String, toolContext: ToolContext?): String {
                checkpoint()
                if (decision != null) {
                    throw IdentificationRejectedException("Multiple terminal decisions")
                }
                val input =
                    try {
                        mapper.readTree(toolInput)
                    } catch (_: RuntimeException) {
                        throw ToolExecutionException(
                            definition,
                            IllegalArgumentException("Supply valid JSON arguments"),
                        )
                    }
                if (validator.validate(input).isNotEmpty()) {
                    throw ToolExecutionException(
                        definition,
                        IllegalArgumentException("Arguments do not match the tool schema"),
                    )
                }
                val result =
                    try {
                        delegate.call(toolInput, toolContext)
                    } catch (error: ToolExecutionException) {
                        // Infrastructure failures and cancellation must reach Temporal, not model feedback.
                        val cause = error.cause
                        if (cause != null && cause !is IllegalArgumentException) {
                            throw cause
                        }
                        throw error
                    }
                checkpoint()
                return result
            }
        }
    }

    private companion object {
        val registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
        val schemas = ConcurrentHashMap<String, NetworkntSchema>()
    }
}

// ===== IdentificationUsageAccumulator.kt =====
internal class IdentificationUsageAccumulator {
    var turns: Int = 0
        private set
    var promptTokens: Long = 0
        private set
    var completionTokens: Long = 0
        private set
    var thoughtsTokens: Long = 0
        private set
    var cachedTokens: Long = 0
        private set
    private val trafficTypes = linkedSetOf<String>()

    fun record(usage: Usage?) {
        turns++
        if (usage == null) {
            return
        }
        promptTokens += usage.promptTokens.toLong()
        completionTokens += usage.completionTokens.toLong()
        val nativeUsage = usage.nativeUsage
        if (nativeUsage is GenerateContentResponseUsageMetadata) {
            nativeUsage.thoughtsTokenCount().ifPresent { thoughtsTokens += it.toLong() }
            nativeUsage.cachedContentTokenCount().ifPresent { cachedTokens += it.toLong() }
            nativeUsage.trafficType().ifPresent { trafficType ->
                val raw = trafficType.toString().trim()
                if (raw.isNotEmpty()) {
                    trafficTypes.add(raw)
                }
            }
        } else if (usage is GoogleGenAiUsage) {
            usage.thoughtsTokenCount?.let { thoughtsTokens += it.toLong() }
            usage.cachedContentTokenCount?.let { cachedTokens += it.toLong() }
            usage.trafficType?.let { trafficTypes.add(it.value) }
        }
    }

    fun toLogPayload(entry: EntrySnapshot): Map<String, Any> = buildMap {
        put("entryId", entry.command.entryId.toString())
        put("model", entry.command.policy.model)
        put("turns", turns)
        put("promptTokens", promptTokens)
        put("completionTokens", completionTokens)
        if (thoughtsTokens > 0) {
            put("thoughtsTokens", thoughtsTokens)
        }
        if (cachedTokens > 0) {
            put("cachedTokens", cachedTokens)
        }
        if (trafficTypes.isNotEmpty()) {
            put("trafficTypes", trafficTypes.joinToString(","))
        }
    }
}

// ===== IdentificationWorkflow.kt =====
data class IdentificationBatch
@JsonCreator
constructor(
    @param:JsonProperty("scope")
    val scope: ScanScope,
    @param:JsonProperty("policy")
    val policy: IdentificationPolicy,
    @param:JsonProperty("after")
    val after: UUID? = null,
    @param:JsonProperty("summary")
    val summary: SyncResult = SyncResult(),
)

@WorkflowInterface
interface IdentificationWorkflow {
    @WorkflowMethod
    fun identify(batch: IdentificationBatch): SyncResult
}

private data class InFlightIdentification(
    val command: IdentificationCommand,
    val result: Promise<IdentificationOutcome>,
)

class IdentificationWorkflowImpl : IdentificationWorkflow {
    override fun identify(batch: IdentificationBatch): SyncResult {
        val policy = batch.policy
        val selection =
            Workflow.newActivityStub(
                IdentificationActivities::class.java,
                IDENTIFICATION_SELECTION_ACTIVITY_OPTIONS,
            )
        val operations =
            Workflow.newActivityStub(
                IdentificationActivities::class.java,
                identificationActivityOptions(policy),
            )
        var after = batch.after
        var summary = batch.summary
        while (true) {
            val entries = selection.select(batch.scope, after, policy.batchSize, policy.identificationVersion)
            if (entries.isEmpty()) {
                return summary
            }
            summary = processBatch(entries, batch, operations, selection, summary)
            after = entries.last()
            if (Workflow.getInfo().isContinueAsNewSuggested) {
                Workflow.continueAsNew(batch.copy(after = after, summary = summary))
            }
        }
    }

    // Rolling sliding window: keep up to policy.concurrency activities in flight and refill a slot
    // as soon as any activity finishes, avoiding head-of-line blocking on slow identifications.
    private fun processBatch(
        entries: List<UUID>,
        batch: IdentificationBatch,
        operations: IdentificationActivities,
        selection: IdentificationActivities,
        initialSummary: SyncResult,
    ): SyncResult {
        val remaining = ArrayDeque(entries)
        val inFlight = mutableListOf<InFlightIdentification>()
        var summary = initialSummary
        var cancellation: CanceledFailure? = null

        while (inFlight.isNotEmpty() || (cancellation == null && remaining.isNotEmpty())) {
            while (cancellation == null && inFlight.size < batch.policy.concurrency && remaining.isNotEmpty()) {
                val id = remaining.removeFirst()
                val command = IdentificationCommand(batch.scope, id, batch.policy)
                val promise = Async.function(operations::identify, command)
                inFlight.add(InFlightIdentification(command, promise))
            }
            if (inFlight.isEmpty()) {
                break
            }
            try {
                Workflow.await { inFlight.any { it.result.isCompleted } }
            } catch (failure: CanceledFailure) {
                cancellation = failure
            }
            // Stop filling slots on cancellation, but drain every started activity.
            val iterator = inFlight.iterator()
            while (iterator.hasNext()) {
                val task = iterator.next()
                if (cancellation == null && !task.result.isCompleted) {
                    continue
                }
                iterator.remove()
                try {
                    summary = summary.record(settle(task, selection))
                } catch (failure: CanceledFailure) {
                    cancellation = failure
                }
            }
        }
        cancellation?.let { throw it }
        return summary
    }

    private fun settle(task: InFlightIdentification, selection: IdentificationActivities): IdentificationOutcome = try {
        task.result.get()
    } catch (failure: ActivityFailure) {
        val cause = failure.cause
        if (cause is CanceledFailure) {
            throw cause
        }
        selection.recordFailure(task.command)
    }
}

// ===== IdentityController.kt =====
@RestController
internal class IdentityController(private val users: UserRepository) {
    @GetMapping("/api/me", produces = [SpringMediaType.APPLICATION_JSON_VALUE])
    fun getCurrentUser(@AuthenticationPrincipal principal: AppPrincipal): AppUser = users.find(principal.userId)
        ?: throw ResponseStatusException(HttpStatus.FORBIDDEN)
}

// ===== IdentityProperties.kt =====
@ConfigurationProperties("app.identity")
internal class IdentityProperties(
    val loginPage: String = "/",
    val loginSuccessUrl: String = "/",
    val loginFailureUrl: String = "/?login=failed",
) {
    init {
        requireRelativeAppPath(loginPage, "app.identity.login-page")
        requireRelativeAppPath(loginSuccessUrl, "app.identity.login-success-url")
        requireRelativeAppPath(loginFailureUrl, "app.identity.login-failure-url")
    }
}

private fun requireRelativeAppPath(path: String, propertyName: String) {
    val uri = runCatching { URI.create(path) }.getOrNull()
    require(uri != null && path.startsWith("/") && !path.startsWith("//") && uri.rawAuthority == null) {
        "$propertyName must be a valid relative application path"
    }
}

// ===== InstalledServices.kt =====
@Component
class InstalledServices(
    inventories: List<ProviderInventorySource>,
    readers: List<ProviderSourceDetailsReader>,
    playback: List<PlaybackSource>,
    simkl: SimklProperties,
    authorizations: List<ProviderAuthorizationHandler>,
) : ServiceCatalog {
    override val inventoryServices = indexByProvider(inventories) { it.provider }.keys
    private val playbackServices = indexByProvider(playback) { it.provider }.keys
    private val watchlistProvider = ServiceProvider.simkl.takeIf { simkl.configured }

    init {
        val missing = inventoryServices - indexByProvider(readers) { it.provider }.keys
        check(missing.isEmpty()) { "Inventory providers without identification evidence: $missing" }
        val advertised = buildSet {
            addAll(this@InstalledServices.inventoryServices)
            addAll(this@InstalledServices.playbackServices)
            addAll(listOfNotNull(this@InstalledServices.watchlistProvider))
        }
        val unlinked = advertised - indexByProvider(authorizations) { it.provider }.keys
        check(unlinked.isEmpty()) { "Services without account authorization: $unlinked" }
    }

    override fun capabilities(provider: ServiceProvider) = buildSet {
        if (provider in inventoryServices) {
            add(ProviderCapability.INVENTORY)
        }
        if (provider in playbackServices) {
            add(ProviderCapability.PLAYBACK)
        }
        if (provider == watchlistProvider) {
            add(ProviderCapability.WATCHLIST)
        }
    }
}

// ===== InventoryActivities.kt =====
@ActivityInterface
interface InventoryActivities {
    fun preparePass(userId: UUID, connectionId: UUID): SyncPass

    fun initialize(scope: ScanScope)

    fun scan(scope: ScanScope): Long

    fun close(scope: ScanScope)
}

@Component("inventoryActivities")
internal class InventoryActivitiesImpl(
    private val inventory: InventoryScanRepository,
    private val scanner: InventoryScanner,
    private val scanPolicy: ScanPolicy,
    private val identification: IdentificationPolicy,
) : InventoryActivities {
    override fun preparePass(userId: UUID, connectionId: UUID): SyncPass {
        val request = inventory.currentRequest(userId, connectionId, scanPolicy)
        return SyncPass(ScanScope(request, inventory.allocateEpoch()), identification)
    }

    override fun initialize(scope: ScanScope) {
        inventory.initialize(scope)
    }

    override fun close(scope: ScanScope) {
        inventory.close(scope)
    }

    override fun scan(scope: ScanScope): Long {
        val context = Activity.getExecutionContext()
        val info = context.info
        return scanner.scan(scope, info.attempt, info.effectiveDeadline()) { context.heartbeat("scanning") }
    }
}

// ===== InventoryCleanup.kt =====
@Repository
class InventoryCleanup(private val dsl: DSLContext) {
    // A returning copy may still be staged. Leave the account alone until its scan closes.
    @Transactional
    fun purgeStaleEntries(batchSize: Int = 500): Int {
        require(batchSize > 0)
        val staleIds =
            dsl
                .select(INVENTORY_ENTRY.ID)
                .from(INVENTORY_ENTRY)
                .join(INVENTORY_SYNC)
                .on(INVENTORY_SYNC.ACCOUNT_ID.eq(INVENTORY_ENTRY.ACCOUNT_ID))
                .where(INVENTORY_ENTRY.LAST_SEEN_EPOCH.lt(INVENTORY_SYNC.COMPLETED_EPOCH))
                .and(INVENTORY_SYNC.SCAN_OPEN.isFalse)
                .orderBy(INVENTORY_ENTRY.ID)
                .limit(batchSize)
                .forUpdate()
                .of(INVENTORY_SYNC, INVENTORY_ENTRY)
                .skipLocked()
                .fetch(INVENTORY_ENTRY.ID)
                .filterNotNull()
        if (staleIds.isEmpty()) {
            return 0
        }
        return dsl
            .deleteFrom(INVENTORY_ENTRY)
            .where(INVENTORY_ENTRY.ID.`in`(staleIds))
            .execute()
    }
}

// ===== InventoryConditions.kt =====

/** Published entries for one owner, including accounts awaiting reconnection. */
fun publishedEntries(ownerId: UUID) = LINKED_ACCOUNT
    .join(INVENTORY_SYNC)
    .on(INVENTORY_SYNC.ACCOUNT_ID.eq(LINKED_ACCOUNT.ID))
    .join(INVENTORY_ENTRY)
    .on(INVENTORY_ENTRY.ACCOUNT_ID.eq(LINKED_ACCOUNT.ID))
    .and(LINKED_ACCOUNT.USER_ID.eq(ownerId))
    .and(INVENTORY_ENTRY.LAST_SEEN_EPOCH.eq(INVENTORY_SYNC.COMPLETED_EPOCH))

/** Published copies with an accepted movie, shared by library, playback and same-owner reuse. */
fun identifiedCopies(ownerId: UUID) = publishedEntries(ownerId)
    .join(ENTRY_IDENTIFICATION)
    .on(ENTRY_IDENTIFICATION.ENTRY_ID.eq(INVENTORY_ENTRY.ID))

// ===== InventoryPage.kt =====
data class InventoryItem(
    val sourceId: String,
    val name: String,
    val infoHash: String,
    val sizeBytes: Long,
    val available: Boolean,
    val addedAt: Instant,
    val completedAt: Instant? = null,
)

data class InventoryPage(
    val entries: List<InventoryItem>,
    val totalCount: Long?,
)

// ===== InventoryPublication.kt =====

/** Called only inside the scan transaction, after locking and checking this account's scan. */
internal class InventoryPublication(private val dsl: DSLContext) {
    fun discard(accountId: UUID) {
        dsl
            .deleteFrom(INVENTORY_SCAN_ITEM)
            .where(INVENTORY_SCAN_ITEM.ACCOUNT_ID.eq(accountId))
            .execute()
    }

    fun stage(accountId: UUID, items: List<InventoryItem>) {
        if (items.isEmpty()) {
            return
        }
        require(items.all { it.available }) { "Only downloaded copies can be staged" }
        val inserted = dsl
            .insertInto(
                INVENTORY_SCAN_ITEM,
                INVENTORY_SCAN_ITEM.ACCOUNT_ID,
                INVENTORY_SCAN_ITEM.SOURCE_ID,
                INVENTORY_SCAN_ITEM.NAME,
                INVENTORY_SCAN_ITEM.HASH,
                INVENTORY_SCAN_ITEM.SIZE_BYTES,
                INVENTORY_SCAN_ITEM.ADDED_AT,
                INVENTORY_SCAN_ITEM.COMPLETED_AT,
            ).valuesOfRows(
                items.map {
                    row(
                        accountId,
                        it.sourceId,
                        it.name,
                        it.infoHash,
                        it.sizeBytes,
                        it.addedAt.atOffset(UTC),
                        it.completedAt?.atOffset(UTC),
                    )
                },
            ).onConflictDoNothing()
            .execute()
        if (inserted != items.size) {
            throw UnstableInventoryException()
        }
    }

    fun merge(accountId: UUID, epoch: Long, previousEpoch: Long, expectedDownloads: Int): Long {
        // Retain the original entry ID, first observed metadata and any identification.
        val merged = dsl
            .insertInto(
                INVENTORY_ENTRY,
                INVENTORY_ENTRY.ACCOUNT_ID,
                INVENTORY_ENTRY.SOURCE_ID,
                INVENTORY_ENTRY.NAME,
                INVENTORY_ENTRY.HASH,
                INVENTORY_ENTRY.SIZE_BYTES,
                INVENTORY_ENTRY.STATUS,
                INVENTORY_ENTRY.ADDED_AT,
                INVENTORY_ENTRY.COMPLETED_AT,
                INVENTORY_ENTRY.LAST_SEEN_EPOCH,
            ).select(
                dsl
                    .select(
                        INVENTORY_SCAN_ITEM.ACCOUNT_ID,
                        INVENTORY_SCAN_ITEM.SOURCE_ID,
                        INVENTORY_SCAN_ITEM.NAME,
                        INVENTORY_SCAN_ITEM.HASH,
                        INVENTORY_SCAN_ITEM.SIZE_BYTES,
                        inline("downloaded"),
                        INVENTORY_SCAN_ITEM.ADDED_AT,
                        INVENTORY_SCAN_ITEM.COMPLETED_AT,
                        inline(epoch),
                    ).from(INVENTORY_SCAN_ITEM)
                    .where(INVENTORY_SCAN_ITEM.ACCOUNT_ID.eq(accountId)),
            ).onConflict(INVENTORY_ENTRY.ACCOUNT_ID, INVENTORY_ENTRY.SOURCE_ID)
            .doUpdate()
            .set(INVENTORY_ENTRY.LAST_SEEN_EPOCH, excluded(INVENTORY_ENTRY.LAST_SEEN_EPOCH))
            .execute()
        if (merged != expectedDownloads) {
            throw UnstableInventoryException()
        }
        discard(accountId)
        // Only previously published entries left behind by this merge count as removals.
        return dsl
            .selectCount()
            .from(INVENTORY_ENTRY)
            .where(INVENTORY_ENTRY.ACCOUNT_ID.eq(accountId))
            .and(INVENTORY_ENTRY.LAST_SEEN_EPOCH.eq(previousEpoch))
            .fetchSingle()
            .value1()
            .toLong()
    }
}

// ===== InventoryScanRepository.kt =====
data class ScanTarget(
    val connectionId: UUID,
    val generation: UUID,
    val requiresReauthorization: Boolean,
)

@Repository
class InventoryScanRepository(
    private val dsl: DSLContext,
    private val services: ServiceCatalog,
) {
    private val publication = InventoryPublication(dsl)

    fun scanTargets(userId: UUID, connectionIds: Set<UUID>): List<ScanTarget> {
        val connections =
            dsl
                .select(
                    LINKED_ACCOUNT.ID,
                    LINKED_ACCOUNT.AUTHORIZATION_GENERATION,
                    LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED,
                ).from(LINKED_ACCOUNT)
                .join(INVENTORY_SYNC)
                .on(INVENTORY_SYNC.ACCOUNT_ID.eq(LINKED_ACCOUNT.ID))
                .where(
                    LINKED_ACCOUNT.ID
                        .`in`(connectionIds)
                        .and(LINKED_ACCOUNT.USER_ID.eq(userId))
                        .and(LINKED_ACCOUNT.PROVIDER.`in`(services.inventoryServices)),
                ).orderBy(INVENTORY_SYNC.ACCOUNT_ID)
                .fetch { row ->
                    ScanTarget(
                        requireNotNull(row[LINKED_ACCOUNT.ID]),
                        requireNotNull(row[LINKED_ACCOUNT.AUTHORIZATION_GENERATION]),
                        requireNotNull(row[LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED]),
                    )
                }
        if (connections.size != connectionIds.size) {
            throw ConnectionNotFoundException()
        }
        return connections
    }

    fun currentRequest(userId: UUID, connectionId: UUID, policy: ScanPolicy): ScanRequest {
        val target = scanTargets(userId, setOf(connectionId)).single()
        if (target.requiresReauthorization) {
            throw ConnectionReauthorizationRequiredException()
        }
        return ScanRequest(userId, connectionId, target.generation, policy)
    }

    // Lost acknowledgements leave harmless sequence gaps; initialization rejects older epochs.
    fun allocateEpoch(): Long = dsl
        .select(field("nextval('inventory_epoch_seq')", Long::class.java))
        .fetchSingle()
        .value1()!!

    @Transactional
    fun initialize(scope: ScanScope) {
        val connection = owned(scope.request)
        if (connection.scanEpoch!! > scope.epoch) {
            throw StaleInventoryScanException()
        }
        if (connection.scanEpoch == scope.epoch) {
            if (!connection.scanOpen!! && !connection.scanCompleted!!) {
                throw StaleInventoryScanException()
            }
            return
        }
        publication.discard(scope.request.connectionId)
        connection.scanEpoch = scope.epoch
        connection.scanOpen = true
        connection.scanCompleted = false
        connection.removedCount = 0L
        connection.scanAttempt = 0
        connection.scanId = null
        connection.scanLeaseUntil = null
        connection.store()
    }

    @Transactional
    fun begin(scope: ScanScope, number: Int, deadline: Instant): ScanStart {
        require(number > 0)
        val connection = current(scope)
        if (connection.scanCompleted!!) {
            return ScanStart.Published(requireNotNull(connection.removedCount))
        }
        if (!connection.scanOpen!! || number < connection.scanAttempt!! || !deadline.isAfter(dsl.databaseNow())) {
            throw StaleInventoryScanException()
        }
        if (number > connection.scanAttempt!!) {
            if (connection.scanId != null) {
                publication.discard(scope.request.connectionId)
            }
            connection.scanAttempt = number
            connection.scanId =
                dsl
                    .select(field("uuidv7()", UUID::class.java))
                    .fetchSingle()
                    .value1()
            connection.scanLeaseUntil = deadline.atOffset(UTC)
            connection.store()
        }
        return ScanAttempt(scope, requireNotNull(connection.scanId), number).also { writable(it, connection) }
    }

    @Transactional
    fun stagePage(attempt: ScanAttempt, entries: List<InventoryItem>) {
        writable(attempt)
        publication.stage(attempt.scope.request.connectionId, entries)
    }

    @Transactional
    fun publish(attempt: ScanAttempt, expectedDownloads: Int): Long {
        val connection = current(attempt.scope)
        if (connection.scanCompleted!! && connection.scanId == attempt.id) {
            return requireNotNull(connection.removedCount)
        }
        writable(attempt, connection)
        val removed = publication.merge(
            attempt.scope.request.connectionId,
            attempt.scope.epoch,
            connection.completedEpoch!!,
            expectedDownloads,
        )
        // A lease expiring during the merge must roll back the entire publication.
        val updated = dsl
            .update(INVENTORY_SYNC)
            .set(INVENTORY_SYNC.COMPLETED_EPOCH, attempt.scope.epoch)
            .set(INVENTORY_SYNC.SCAN_COMPLETED, true)
            .set(INVENTORY_SYNC.REMOVED_COUNT, removed)
            .set(INVENTORY_SYNC.SCAN_OPEN, false)
            .set(INVENTORY_SYNC.LAST_SYNCED_AT, databaseTimestamp())
            .where(INVENTORY_SYNC.ACCOUNT_ID.eq(attempt.scope.request.connectionId))
            .and(INVENTORY_SYNC.SCAN_LEASE_UNTIL.gt(databaseTimestamp()))
            .execute()
        if (updated != 1) {
            throw StaleInventoryScanException()
        }
        return removed
    }

    @Transactional
    fun close(scope: ScanScope) {
        val parent =
            dsl
                .select(LINKED_ACCOUNT.ID)
                .from(LINKED_ACCOUNT)
                .where(
                    LINKED_ACCOUNT.ID
                        .eq(scope.request.connectionId)
                        .and(LINKED_ACCOUNT.USER_ID.eq(scope.request.userId))
                        .and(LINKED_ACCOUNT.AUTHORIZATION_GENERATION.eq(scope.request.authorizationGeneration)),
                ).forUpdate()
                .fetchOne() ?: return
        val closed = dsl
            .update(INVENTORY_SYNC)
            .set(INVENTORY_SYNC.SCAN_OPEN, false)
            .where(
                INVENTORY_SYNC.ACCOUNT_ID
                    .eq(parent[LINKED_ACCOUNT.ID])
                    .and(INVENTORY_SYNC.SCAN_EPOCH.eq(scope.epoch))
                    .and(INVENTORY_SYNC.SCAN_OPEN.isTrue),
            ).execute()
        if (closed == 1) {
            publication.discard(scope.request.connectionId)
        }
    }

    private fun owned(request: ScanRequest): InventorySyncRecord {
        val parent =
            dsl
                .select(
                    LINKED_ACCOUNT.ID,
                    LINKED_ACCOUNT.AUTHORIZATION_GENERATION,
                    LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED,
                ).from(LINKED_ACCOUNT)
                .where(
                    LINKED_ACCOUNT.ID
                        .eq(request.connectionId)
                        .and(LINKED_ACCOUNT.USER_ID.eq(request.userId))
                        .and(LINKED_ACCOUNT.PROVIDER.`in`(services.inventoryServices)),
                ).forUpdate()
                .fetchOne() ?: throw ConnectionNotFoundException()
        if (parent[LINKED_ACCOUNT.AUTHORIZATION_GENERATION] != request.authorizationGeneration) {
            throw StaleInventoryScanException()
        }
        if (parent[LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED] == true) {
            throw ConnectionReauthorizationRequiredException()
        }
        // Same parent -> extension lock order as reauthorization; check the clock only after both locks.
        return dsl
            .selectFrom(INVENTORY_SYNC)
            .where(INVENTORY_SYNC.ACCOUNT_ID.eq(parent[LINKED_ACCOUNT.ID]))
            .forUpdate()
            .fetchOne() ?: throw ConnectionNotFoundException()
    }

    private fun current(scope: ScanScope): InventorySyncRecord = owned(scope.request).also {
        if (it.scanEpoch != scope.epoch) {
            throw StaleInventoryScanException()
        }
    }

    private fun writable(attempt: ScanAttempt, connection: InventorySyncRecord = current(attempt.scope)) {
        if (!connection.scanOpen!! || connection.scanCompleted!! || connection.scanId != attempt.id ||
            connection.scanAttempt != attempt.number ||
            !connection.scanLeaseUntil!!
                .toInstant()
                .isAfter(dsl.databaseNow())
        ) {
            throw StaleInventoryScanException()
        }
    }
}

// ===== InventoryScanner.kt =====
private val inventoryScannerLogger = KotlinLogging.logger("vault.medialibrary.InventoryScanner")

@Service
class InventoryScanner(
    private val inventory: InventoryScanRepository,
    private val provider: InventorySource,
) {
    fun scan(scope: ScanScope, number: Int, deadline: Instant, checkpoint: () -> Unit): Long {
        val attempt = when (val start = inventory.begin(scope, number, deadline)) {
            is ScanStart.Published -> return start.removed
            is ScanAttempt -> start
        }
        val request = scope.request
        val progress = ScanProgress(request.policy.pageSize)
        do {
            checkpoint()
            val response = provider.listPage(
                userId = request.userId,
                connectionId = request.connectionId,
                page = progress.nextPage,
                limit = request.policy.pageSize,
                authorizationGeneration = request.authorizationGeneration,
            )
            checkpoint()
            val downloaded = progress.accept(response)
            inventory.stagePage(attempt, downloaded)
        } while (!progress.complete)
        checkpoint()
        val removed = inventory.publish(attempt, expectedDownloads = progress.downloaded)
        inventoryScannerLogger.atInfo {
            message = "Inventory scan published"
            payload = mapOf(
                "connectionId" to request.connectionId,
                "epoch" to scope.epoch,
                "attempt" to number,
                "observed" to progress.observed,
                "skippedCount" to progress.skipped,
                "removed" to removed,
            )
        }
        return removed
    }
}

// ===== InventorySource.kt =====

/** Pull capability: lists paginated inventory entries from a connected debrid account. */
interface InventorySource {
    fun listPage(
        userId: UUID,
        connectionId: UUID,
        page: Int,
        limit: Int,
        authorizationGeneration: UUID? = null,
    ): InventoryPage
}

/** Provider-specific implementation of [InventorySource], receiving an ownership- and generation-fenced connection. */
interface ProviderInventorySource {
    val provider: ServiceProvider

    fun listPage(connection: LinkedAccount, page: Int, limit: Int): InventoryPage
}

@Component
class RoutingInventorySource(
    private val connections: LinkedAccountRepository,
    sources: List<ProviderInventorySource>,
) : InventorySource {
    private val byProvider = indexByProvider(sources) { it.provider }

    override fun listPage(
        userId: UUID,
        connectionId: UUID,
        page: Int,
        limit: Int,
        authorizationGeneration: UUID?,
    ): InventoryPage {
        val connection = resolveConnection(connections, userId, connectionId, authorizationGeneration)
        val adapter = byProvider[connection.provider] ?: throw ConnectionNotFoundException()
        return adapter.listPage(connection, page, limit)
    }
}

// ===== KeysetPagination.kt =====
internal fun <R, T> keysetPage(
    rows: List<R>,
    limit: Int,
    transform: (R) -> T,
    cursorOf: (R) -> LibraryCursor,
): CursorPage<T> {
    require(limit > 0)
    val pageRows = rows.take(limit)
    val nextCursor = if (rows.size > limit) {
        CursorCodec.encode(cursorOf(pageRows.last()))
    } else {
        null
    }
    return CursorPage(items = pageRows.map(transform), nextCursor = nextCursor)
}

// ===== LibraryController.kt =====
private const val MOVIES_PATH = "/api/library/movies"
private const val CONNECTION_ID_PARAM = "connectionId"
private const val LIBRARY_CONTROLLER_MAX_SEARCH_LENGTH = 150
private const val MAX_CONNECTION_FILTERS = 100
private const val LIBRARY_CONTROLLER_MAX_CURSOR_LENGTH = 512
private const val LIBRARY_CONTROLLER_DEFAULT_PAGE_LIMIT = "48"
private const val LIBRARY_CONTROLLER_MAX_PAGE_LIMIT = 100L

@RestController
@RequestMapping(MOVIES_PATH, produces = [HttpMediaType.APPLICATION_JSON_VALUE])
internal class LibraryController(private val library: LibraryQueries) {
    @GetMapping
    fun listLibraryMovies(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @RequestParam(defaultValue = "movie")
        type: MediaType,
        @RequestParam(defaultValue = "RECENT")
        sort: LibrarySort,
        @RequestParam(defaultValue = "ALL")
        watched: WatchedFilter,
        @RequestParam(defaultValue = "")
        @Size(max = LIBRARY_CONTROLLER_MAX_SEARCH_LENGTH)
        search: String,
        @RequestParam(name = CONNECTION_ID_PARAM, defaultValue = "")
        @Size(max = MAX_CONNECTION_FILTERS)
        connectionIds: Set<UUID>,
        @RequestParam(required = false)
        @Size(max = LIBRARY_CONTROLLER_MAX_CURSOR_LENGTH)
        cursor: String?,
        @RequestParam(defaultValue = LIBRARY_CONTROLLER_DEFAULT_PAGE_LIMIT)
        @Min(1)
        @Max(LIBRARY_CONTROLLER_MAX_PAGE_LIMIT)
        limit: Int,
    ): CursorPage<LibraryMovie> = library.list(
        principal.userId,
        LibraryFilter(type, sort, watched, search.trim(), connectionIds),
        cursor,
        limit,
    )

    @GetMapping("/{id}")
    fun getLibraryMovie(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
    ): LibraryMovie = library.get(principal.userId, id)

    @GetMapping("/{id}/copies")
    fun listLibraryCopies(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
        @RequestParam(name = CONNECTION_ID_PARAM, defaultValue = "")
        @Size(max = MAX_CONNECTION_FILTERS)
        connectionIds: Set<UUID>,
        @RequestParam(required = false)
        @Size(max = LIBRARY_CONTROLLER_MAX_CURSOR_LENGTH)
        cursor: String?,
        @RequestParam(defaultValue = LIBRARY_CONTROLLER_DEFAULT_PAGE_LIMIT)
        @Min(1)
        @Max(LIBRARY_CONTROLLER_MAX_PAGE_LIMIT)
        limit: Int,
    ): CursorPage<LibraryCopy> = library.listCopies(principal.userId, id, cursor, limit, connectionIds)
}

// ===== LibraryCursor.kt =====
internal sealed interface LibraryCursor {
    data class Recent(
        val addedAt: OffsetDateTime,
        val id: UUID,
    ) : LibraryCursor
    data class Title(val id: UUID) : LibraryCursor
    data class Copy(
        val reconnect: Boolean,
        val resolution: Int,
        val bytes: Long,
        val id: UUID,
    ) : LibraryCursor
}

internal object CursorCodec {
    fun encode(cursor: LibraryCursor): String {
        val value = when (cursor) {
            is LibraryCursor.Recent -> "recent|${cursor.id}|${cursor.addedAt}"
            is LibraryCursor.Title -> "title|${cursor.id}"
            is LibraryCursor.Copy -> "copy|${cursor.id}|${cursor.reconnect}|${cursor.resolution}|${cursor.bytes}"
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray())
    }

    inline fun <reified T : LibraryCursor> decode(raw: String?): T? {
        if (raw.isNullOrBlank()) {
            return null
        }
        return parse(raw) as? T ?: throw InvalidCursorException()
    }

    fun parse(raw: String): LibraryCursor = try {
        val fields = Base64
            .getUrlDecoder()
            .decode(raw)
            .decodeToString()
            .split('|')
        val id = UUID.fromString(fields.getOrNull(1) ?: throw InvalidCursorException())
        require(id.toString() == fields[1])
        when {
            fields.first() == "recent" && fields.size == 3 -> LibraryCursor.Recent(OffsetDateTime.parse(fields[2]), id)

            fields.first() == "title" && fields.size == 2 -> LibraryCursor.Title(id)

            fields.first() == "copy" && fields.size == 5 -> {
                val resolution = fields[3].toInt()
                val bytes = fields[4].toLong()
                require(resolution >= 0 && bytes >= 0)
                LibraryCursor.Copy(fields[2].toBooleanStrict(), resolution, bytes, id)
            }

            else -> throw InvalidCursorException()
        }
    } catch (_: IllegalArgumentException) {
        throw InvalidCursorException()
    } catch (_: DateTimeException) {
        throw InvalidCursorException()
    }
}

// ===== LibraryFilter.kt =====
enum class LibrarySort { RECENT, TITLE }

enum class WatchedFilter { ALL, UNWATCHED, WATCHED }

data class LibraryFilter(
    val type: MediaType = MediaType.movie,
    val sort: LibrarySort = LibrarySort.RECENT,
    val watched: WatchedFilter = WatchedFilter.ALL,
    val search: String = "",
    val connectionIds: Set<UUID> = emptySet(),
)

// ===== LibraryMovie.kt =====
@Suppress("EnumEntryName")
enum class MediaType { movie, }

class LibraryMovieNotFoundException : RuntimeException("Library movie not found")

class InventoryAccountNotFoundException : RuntimeException("Inventory account not found")

data class LibraryMovie(
    val id: UUID,
    val type: MediaType,
    val title: String,
    val backdropUrl: URI?,
    val youtubeTrailerKey: String?,
    val logoUrl: URI? = null,
    val watchStatus: WatchStatus = WatchStatus.NONE,
    val releasedDate: LocalDate?,
    val runtimeMinutes: Int?,
    val genres: List<String>,
) {
    val watched: Boolean get() = watchStatus == WatchStatus.WATCHED
}

data class LibraryCopy(
    val id: UUID,
    val connectionId: UUID,
    val name: String,
    val sizeBytes: Long,
    val videoResolution: String?,
)

// ===== LibraryQueries.kt =====
@Repository
class LibraryQueries(private val dsl: DSLContext) {
    fun get(userId: UUID, movieId: UUID): LibraryMovie =
        movies(userId, LibraryFilter(), null, 1, movieId).items.singleOrNull() ?: throw LibraryMovieNotFoundException()

    // Account validation, the title anchor and the page must observe the same publication.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun list(userId: UUID, filter: LibraryFilter, cursor: String?, limit: Int): CursorPage<LibraryMovie> =
        movies(userId, filter, cursor, limit, null)

    private fun movies(
        userId: UUID,
        filter: LibraryFilter,
        cursor: String?,
        limit: Int,
        movieId: UUID?,
    ): CursorPage<LibraryMovie> {
        val copies = dsl.visibleCopies(userId, filter.connectionIds)
        val newest = DSL.max(INVENTORY_ENTRY.ADDED_AT)
        val latest = newest.`as`("latest")
        val identifiedMovie = ENTRY_IDENTIFICATION.MEDIA_ID
        val recent = filter.sort == LibrarySort.RECENT
        val recentCursor = if (recent) {
            CursorCodec.decode<LibraryCursor.Recent>(cursor)
        } else {
            null
        }
        val grouped = dsl
            .select(identifiedMovie, latest)
            .from(copies)
            .where(movieId?.let(identifiedMovie::eq) ?: DSL.noCondition())
            .groupBy(identifiedMovie)
            .having(
                recentCursor?.let { newest.lt(it.addedAt).or(newest.eq(it.addedAt).and(identifiedMovie.gt(it.id))) }
                    ?: DSL.noCondition(),
            )
        // Every identification references a movie. Only page before joining the catalog
        // when neither the movie nor its watch status can change membership or order.
        val membership = if (recent && filter.search.isEmpty() && filter.watched == WatchedFilter.ALL) {
            grouped.orderBy(latest.desc(), identifiedMovie.asc()).limit(limit + 1)
        } else {
            grouped
        }.asTable("membership")
        val added = requireNotNull(membership.field(latest))
        val title = DSL.lower(MEDIA.TITLE)
        val status = DSL.coalesce(
            DSL
                .select(WATCH_STATUS.STATUS)
                .from(WATCH_STATUS)
                .join(LINKED_ACCOUNT)
                .on(LINKED_ACCOUNT.ID.eq(WATCH_STATUS.ACCOUNT_ID))
                .where(LINKED_ACCOUNT.USER_ID.eq(userId))
                .and(WATCH_STATUS.MEDIA_ID.eq(MEDIA.ID))
                .asField<String>(),
            DSL.inline(WatchStatus.NONE.stored),
        )
        val watched = status.eq(WatchStatus.WATCHED.stored)
        val watchFilter = when (filter.watched) {
            WatchedFilter.ALL -> DSL.noCondition()
            WatchedFilter.WATCHED -> watched
            WatchedFilter.UNWATCHED -> watched.not()
        }
        val query = dsl
            .select(
                MEDIA.ID, MEDIA.TYPE, MEDIA.TITLE, MEDIA.BACKDROP_URL, MEDIA.YOUTUBE_TRAILER_KEY,
                MEDIA.RELEASED_DATE, MEDIA.RUNTIME_MINUTES, MEDIA.GENRES, added, status, MEDIA.LOGO_URL,
            ).from(MEDIA)
            .join(membership)
            .on(MEDIA.ID.eq(requireNotNull(membership.field(ENTRY_IDENTIFICATION.MEDIA_ID))))
            .where(MEDIA.TYPE.eq(filter.type.name))
            .and(
                filter.search.takeIf(String::isNotEmpty)?.let { MEDIA.TITLE.containsIgnoreCase(it) }
                    ?: DSL.noCondition(),
            ).and(watchFilter)
        val rows = when (filter.sort) {
            LibrarySort.TITLE -> {
                val after = CursorCodec.decode<LibraryCursor.Title>(cursor)
                val ordered = query.orderBy(title.asc(), MEDIA.ID.asc())
                val page = if (after != null) {
                    // Use PostgreSQL's ordering key without putting unbounded title text in a URL.
                    val key = dsl
                        .select(title)
                        .from(MEDIA)
                        .where(MEDIA.ID.eq(after.id))
                        .andExists(DSL.selectOne().from(copies).where(ENTRY_IDENTIFICATION.MEDIA_ID.eq(after.id)))
                        .fetchOne(title) ?: throw InvalidCursorException()
                    ordered.seek(key, after.id).limit(limit + 1)
                } else {
                    ordered.limit(limit + 1)
                }
                page.fetch()
            }

            LibrarySort.RECENT -> query.orderBy(added.desc(), MEDIA.ID.asc()).limit(limit + 1).fetch()
        }
        return keysetPage(rows, limit, transform = { row ->
            LibraryMovie(
                id = requireNotNull(row[MEDIA.ID]),
                type = MediaType.valueOf(requireNotNull(row[MEDIA.TYPE])),
                title = requireNotNull(row[MEDIA.TITLE]),
                backdropUrl = row[MEDIA.BACKDROP_URL]?.let(URI::create),
                youtubeTrailerKey = row[MEDIA.YOUTUBE_TRAILER_KEY],
                logoUrl = row[MEDIA.LOGO_URL]?.let(URI::create),
                watchStatus = WatchStatus.fromStored(requireNotNull(row[status])),
                releasedDate = row[MEDIA.RELEASED_DATE],
                runtimeMinutes = row[MEDIA.RUNTIME_MINUTES],
                genres = row[MEDIA.GENRES]?.filterNotNull() ?: emptyList(),
            )
        }, cursorOf = { row ->
            val id = requireNotNull(row[MEDIA.ID])
            when (filter.sort) {
                LibrarySort.TITLE -> LibraryCursor.Title(id)
                LibrarySort.RECENT -> LibraryCursor.Recent(requireNotNull(row[added]), id)
            }
        })
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun listCopies(
        userId: UUID,
        movieId: UUID,
        cursor: String?,
        limit: Int,
        connectionIds: Set<UUID> = emptySet(),
    ): CursorPage<LibraryCopy> {
        val after = CursorCodec.decode<LibraryCursor.Copy>(cursor)
        val ordered = orderedCopies(userId, movieId, connectionIds)
        val page = if (after != null) {
            ordered.seek(after.reconnect, after.resolution, after.bytes, after.id).limit(limit + 1)
        } else {
            ordered.limit(limit + 1)
        }
        return keysetPage(page.fetch(), limit, transform = ::copyOf, cursorOf = { row ->
            LibraryCursor.Copy(
                requireNotNull(row[LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED]),
                row[copyRank],
                requireNotNull(row[INVENTORY_ENTRY.SIZE_BYTES]),
                requireNotNull(row[INVENTORY_ENTRY.ID]),
            )
        })
    }

    private val copyRank = DSL
        .choose(ENTRY_IDENTIFICATION.VIDEO_RESOLUTION)
        .`when`("4320p", 8)
        .`when`("2160p", 7)
        .`when`("1440p", 6)
        .`when`("1080p", 5)
        .`when`("720p", 4)
        .`when`("576p", 3)
        .`when`("480p", 2)
        .`when`("SD", 1)
        .otherwise(0)

    private fun orderedCopies(userId: UUID, movieId: UUID, connectionIds: Set<UUID>) = dsl
        .select(
            INVENTORY_ENTRY.ID,
            INVENTORY_ENTRY.ACCOUNT_ID,
            INVENTORY_ENTRY.NAME,
            INVENTORY_ENTRY.SIZE_BYTES,
            ENTRY_IDENTIFICATION.VIDEO_RESOLUTION,
            LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED,
            copyRank,
        ).from(dsl.visibleCopies(userId, connectionIds))
        .where(ENTRY_IDENTIFICATION.MEDIA_ID.eq(movieId))
        .orderBy(
            LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED.asc(),
            copyRank.desc(),
            INVENTORY_ENTRY.SIZE_BYTES.desc(),
            INVENTORY_ENTRY.ID.asc(),
        )

    private fun copyOf(row: Record) = LibraryCopy(
        id = requireNotNull(row[INVENTORY_ENTRY.ID]),
        connectionId = requireNotNull(row[INVENTORY_ENTRY.ACCOUNT_ID]),
        name = requireNotNull(row[INVENTORY_ENTRY.NAME]),
        sizeBytes = requireNotNull(row[INVENTORY_ENTRY.SIZE_BYTES]),
        videoResolution = row[ENTRY_IDENTIFICATION.VIDEO_RESOLUTION],
    )

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun detail(userId: UUID, mediaId: UUID): MediaDetail {
        val row =
            dsl
                .select(
                    MEDIA.ID,
                    MEDIA.TYPE,
                    MEDIA.TITLE,
                    MEDIA.YEAR,
                    MEDIA.OVERVIEW,
                    MEDIA.DIRECTOR,
                    MEDIA.CERTIFICATION,
                    MEDIA.RELEASED_DATE,
                    MEDIA.RUNTIME_MINUTES,
                    MEDIA.GENRES,
                    MEDIA.BACKDROP_URL,
                    MEDIA.POSTER_URL,
                    MEDIA.LOGO_URL,
                    MEDIA.YOUTUBE_TRAILER_KEY,
                ).from(MEDIA)
                .where(MEDIA.ID.eq(mediaId))
                .fetchOne() ?: throw LibraryMovieNotFoundException()

        val externalIds = loadExternalIds(mediaId)
        val watchStatus = loadWatchStatus(userId, mediaId)
        // The Library page filter does not restrict a movie's own detail page.
        val entries = orderedCopies(userId, mediaId, emptySet()).fetch(::copyOf)

        return MediaDetail(
            id = requireNotNull(row[MEDIA.ID]),
            type = MediaType.valueOf(requireNotNull(row[MEDIA.TYPE])),
            title = requireNotNull(row[MEDIA.TITLE]),
            year = row[MEDIA.YEAR],
            overview = row[MEDIA.OVERVIEW],
            director = row[MEDIA.DIRECTOR],
            certification = row[MEDIA.CERTIFICATION],
            releasedDate = row[MEDIA.RELEASED_DATE],
            runtimeMinutes = row[MEDIA.RUNTIME_MINUTES],
            genres = row[MEDIA.GENRES]?.filterNotNull() ?: emptyList(),
            backdropUrl = row[MEDIA.BACKDROP_URL]?.let(URI::create),
            posterUrl = row[MEDIA.POSTER_URL]?.let(URI::create),
            logoUrl = row[MEDIA.LOGO_URL]?.let(URI::create),
            youtubeTrailerKey = row[MEDIA.YOUTUBE_TRAILER_KEY],
            watchStatus = watchStatus,
            externalIds = externalIds,
            entries = entries,
        )
    }

    fun findExternalIds(mediaId: UUID): MediaExternalIds? {
        val exists =
            dsl
                .fetchExists(
                    dsl
                        .selectOne()
                        .from(MEDIA)
                        .where(MEDIA.ID.eq(mediaId)),
                )
        if (!exists) {
            return null
        }
        return loadExternalIds(mediaId)
    }

    private fun loadExternalIds(mediaId: UUID): MediaExternalIds {
        val rows =
            dsl
                .select(
                    MEDIA_EXTERNAL_ID.SOURCE,
                    MEDIA_EXTERNAL_ID.EXTERNAL_ID,
                    MEDIA_EXTERNAL_ID.SLUG,
                ).from(MEDIA_EXTERNAL_ID)
                .where(MEDIA_EXTERNAL_ID.MEDIA_ID.eq(mediaId))
                .fetch()
        var simklId: Long? = null
        var simklSlug: String? = null
        var tmdbId: Long? = null
        var imdbId: String? = null
        for (r in rows) {
            val source = r[MEDIA_EXTERNAL_ID.SOURCE]?.lowercase()
            val extId = r[MEDIA_EXTERNAL_ID.EXTERNAL_ID]?.trim()
            when (source) {
                "simkl" -> {
                    simklId = extId?.toLongOrNull()
                    simklSlug = r[MEDIA_EXTERNAL_ID.SLUG]?.trim()?.takeIf { it.matches(Regex("[a-zA-Z0-9_-]+")) }
                }

                "tmdb" -> {
                    tmdbId = extId?.toLongOrNull()
                }

                "imdb" -> {
                    imdbId = extId?.takeIf { it.matches(Regex("[a-zA-Z0-9_-]+")) }
                }
            }
        }
        val simklUrl =
            simklId?.let { id ->
                if (simklSlug != null) {
                    URI.create("https://simkl.com/movies/$id/$simklSlug")
                } else {
                    URI.create("https://simkl.com/movies/$id")
                }
            }
        return MediaExternalIds(
            simklId = simklId,
            simklSlug = simklSlug,
            simklUrl = simklUrl,
            tmdbId = tmdbId,
            imdbId = imdbId,
        )
    }

    private fun loadWatchStatus(userId: UUID, mediaId: UUID): WatchStatus {
        val row = dsl
            .select(WATCH_STATUS.STATUS)
            .from(WATCH_STATUS)
            .join(LINKED_ACCOUNT)
            .on(LINKED_ACCOUNT.ID.eq(WATCH_STATUS.ACCOUNT_ID))
            .where(LINKED_ACCOUNT.USER_ID.eq(userId))
            .and(WATCH_STATUS.MEDIA_ID.eq(mediaId))
            .fetchOne() ?: return WatchStatus.NONE
        return WatchStatus.fromStored(requireNotNull(row[WATCH_STATUS.STATUS]))
    }
}

// ===== LinkedAccount.kt =====

/** Detached authorization snapshot. Credential material must never appear in diagnostics. */
data class LinkedAccount(
    val id: UUID,
    val userId: UUID,
    val provider: ServiceProvider,
    val externalAccountId: String,
    val credentials: ByteArray,
    val authorizationGeneration: UUID,
    val reauthorizationRequired: Boolean = false,
    val refreshLeaseId: UUID? = null,
) {
    override fun toString() = "LinkedAccount(id=$id, provider=$provider)"
}

// ===== LinkedAccountRepository.kt =====
private fun LinkedAccountRecord.snapshot() = LinkedAccount(
    id = requireNotNull(id),
    userId = requireNotNull(userId),
    provider = requireNotNull(provider),
    externalAccountId = requireNotNull(externalAccountId),
    credentials = requireNotNull(credentials),
    authorizationGeneration = requireNotNull(authorizationGeneration),
    reauthorizationRequired = requireNotNull(reauthorizationRequired),
    refreshLeaseId = refreshLeaseId,
)

@Repository
class LinkedAccountRepository(
    private val dsl: DSLContext,
    private val settings: ConnectionProperties,
) {
    private fun summaries(userId: UUID) = dsl
        .select(
            LINKED_ACCOUNT.ID,
            LINKED_ACCOUNT.EXTERNAL_ACCOUNT_ID,
            LINKED_ACCOUNT.PROVIDER,
            LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED,
            INVENTORY_SYNC.LAST_SYNCED_AT,
        ).from(LINKED_ACCOUNT)
        .leftJoin(INVENTORY_SYNC)
        .on(INVENTORY_SYNC.ACCOUNT_ID.eq(LINKED_ACCOUNT.ID))
        .where(LINKED_ACCOUNT.USER_ID.eq(userId))

    private fun summaryOf(row: Record): Connection {
        val provider = requireNotNull(row[LINKED_ACCOUNT.PROVIDER])
        val externalAccountId = requireNotNull(row[LINKED_ACCOUNT.EXTERNAL_ACCOUNT_ID])
        return Connection(
            id = requireNotNull(row[LINKED_ACCOUNT.ID]),
            externalAccountId = externalAccountId,
            provider = provider,
            status =
            if (row[LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED] == true) {
                ConnectionStatus.REAUTHORIZATION_REQUIRED
            } else {
                ConnectionStatus.ACTIVE
            },
            lastSyncedAt = row[INVENTORY_SYNC.LAST_SYNCED_AT]?.toInstant(),
            accountUrl = provider.accountUrl(externalAccountId),
        )
    }

    fun listSummaries(userId: UUID): List<Connection> = summaries(userId)
        .orderBy(LINKED_ACCOUNT.ID)
        .fetch(::summaryOf)

    fun summary(userId: UUID, id: UUID): Connection = summaries(userId)
        .and(LINKED_ACCOUNT.ID.eq(id))
        .fetchOne(::summaryOf) ?: throw ConnectionNotFoundException()

    fun ownedIds(userId: UUID): List<UUID> = dsl
        .select(LINKED_ACCOUNT.ID)
        .from(LINKED_ACCOUNT)
        .where(LINKED_ACCOUNT.USER_ID.eq(userId))
        .orderBy(LINKED_ACCOUNT.ID)
        .fetch { requireNotNull(it.value1()) }

    fun requireOwned(userId: UUID, id: UUID) {
        if (!dsl.fetchExists(LINKED_ACCOUNT, LINKED_ACCOUNT.USER_ID.eq(userId), LINKED_ACCOUNT.ID.eq(id))) {
            throw ConnectionNotFoundException()
        }
    }

    fun hasAccount(userId: UUID, provider: ServiceProvider): Boolean =
        dsl.fetchExists(LINKED_ACCOUNT, LINKED_ACCOUNT.USER_ID.eq(userId), LINKED_ACCOUNT.PROVIDER.eq(provider))

    /** Capture the grant before contacting the provider. A later reconnect must never replace this target. */
    fun reconnectTarget(userId: UUID, provider: ServiceProvider, id: UUID): AuthorizedAccount {
        val generation = dsl
            .select(LINKED_ACCOUNT.AUTHORIZATION_GENERATION)
            .from(LINKED_ACCOUNT)
            .where(LINKED_ACCOUNT.ID.eq(id))
            .and(LINKED_ACCOUNT.USER_ID.eq(userId))
            .and(LINKED_ACCOUNT.PROVIDER.eq(provider))
            .fetchOne(LINKED_ACCOUNT.AUTHORIZATION_GENERATION) ?: throw ConnectionNotFoundException()
        return AuthorizedAccount(OwnerId(userId), LinkedAccountId(id), generation)
    }

    fun findOwned(userId: UUID, id: UUID): LinkedAccount? = dsl
        .selectFrom(LINKED_ACCOUNT)
        .where(
            LINKED_ACCOUNT.ID
                .eq(id)
                .and(LINKED_ACCOUNT.USER_ID.eq(userId)),
        ).fetchOne()
        ?.snapshot()

    fun findSingleAccount(userId: UUID, provider: ServiceProvider): LinkedAccount? = dsl
        .selectFrom(LINKED_ACCOUNT)
        .where(
            LINKED_ACCOUNT.USER_ID
                .eq(userId)
                .and(LINKED_ACCOUNT.PROVIDER.eq(provider)),
        ).fetchOne()
        ?.snapshot()

    fun linkAccount(provider: ServiceProvider, userId: UUID, externalAccountId: String, credentials: ByteArray): UUID =
        try {
            requireNotNull(
                dsl
                    .insertInto(LINKED_ACCOUNT)
                    .set(LINKED_ACCOUNT.USER_ID, userId)
                    .set(LINKED_ACCOUNT.PROVIDER, provider)
                    .set(LINKED_ACCOUNT.EXTERNAL_ACCOUNT_ID, externalAccountId)
                    .set(LINKED_ACCOUNT.CREDENTIALS, credentials)
                    .set(LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED, false)
                    .onConflict(
                        LINKED_ACCOUNT.USER_ID,
                        LINKED_ACCOUNT.PROVIDER,
                        LINKED_ACCOUNT.EXTERNAL_ACCOUNT_ID,
                    ).doUpdate()
                    .set(LINKED_ACCOUNT.CREDENTIALS, credentials)
                    .set(LINKED_ACCOUNT.AUTHORIZATION_GENERATION, field("uuidv7()", UUID::class.java))
                    .set(LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED, false)
                    .setNull(LINKED_ACCOUNT.REFRESH_LEASE_ID)
                    .setNull(LINKED_ACCOUNT.REFRESH_LEASE_UNTIL)
                    .returningResult(LINKED_ACCOUNT.ID)
                    .fetchSingle(LINKED_ACCOUNT.ID),
            )
        } catch (error: DuplicateKeyException) {
            if (provider.accountCardinality == AccountCardinality.SINGLE) {
                throw AccountLimitException()
            }
            throw error
        }

    /** Called inside the link transaction before rotating any credentials. */
    @Transactional(propagation = Propagation.MANDATORY)
    fun lockReconnectTarget(target: AuthorizedAccount, provider: ServiceProvider, externalId: String) {
        dsl
            .select(LINKED_ACCOUNT.ID)
            .from(LINKED_ACCOUNT)
            .where(LINKED_ACCOUNT.ID.eq(target.account.value))
            .and(LINKED_ACCOUNT.USER_ID.eq(target.owner.value))
            .and(LINKED_ACCOUNT.PROVIDER.eq(provider))
            .and(LINKED_ACCOUNT.EXTERNAL_ACCOUNT_ID.eq(externalId))
            .and(LINKED_ACCOUNT.AUTHORIZATION_GENERATION.eq(target.authorizationGeneration))
            .forUpdate()
            .fetchOne() ?: throw ReconnectMismatchException()
    }

    // Refresh rotates credentials without changing the grant generation.
    fun markReauthorizationRequired(account: LinkedAccount, leaseId: UUID? = null) {
        val leaseMatches = if (leaseId == null) {
            LINKED_ACCOUNT.REFRESH_LEASE_ID.isNull.or(LINKED_ACCOUNT.REFRESH_LEASE_UNTIL.le(databaseTimestamp()))
        } else {
            LINKED_ACCOUNT.REFRESH_LEASE_ID
                .eq(leaseId)
                .and(LINKED_ACCOUNT.REFRESH_LEASE_UNTIL.gt(databaseTimestamp()))
        }
        val changed = dsl
            .update(LINKED_ACCOUNT)
            .set(LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED, true)
            .where(LINKED_ACCOUNT.ID.eq(account.id))
            .and(LINKED_ACCOUNT.USER_ID.eq(account.userId))
            .and(LINKED_ACCOUNT.AUTHORIZATION_GENERATION.eq(account.authorizationGeneration))
            .and(LINKED_ACCOUNT.CREDENTIALS.eq(account.credentials))
            .and(leaseMatches)
            .execute()
        if (changed != 1) {
            throw ConnectionBusyException()
        }
    }

    internal fun deleteOwned(account: LinkedAccount) {
        val deleted = dsl
            .deleteFrom(LINKED_ACCOUNT)
            .where(LINKED_ACCOUNT.ID.eq(account.id))
            .and(LINKED_ACCOUNT.USER_ID.eq(account.userId))
            .and(LINKED_ACCOUNT.AUTHORIZATION_GENERATION.eq(account.authorizationGeneration))
            .execute()
        if (deleted != 1) {
            throw ConnectionNotFoundException()
        }
    }

    @Transactional
    fun linkInventoryAccount(
        provider: ServiceProvider,
        userId: UUID,
        externalAccountId: String,
        credentials: ByteArray,
    ): UUID {
        // Always lock the parent account before its inventory sync extension, including reauthorization.
        val id = linkAccount(provider, userId, externalAccountId, credentials)
        dsl
            .insertInto(INVENTORY_SYNC)
            .set(INVENTORY_SYNC.ACCOUNT_ID, id)
            .onConflict(INVENTORY_SYNC.ACCOUNT_ID)
            .doUpdate()
            .set(INVENTORY_SYNC.SCAN_OPEN, false)
            .execute()
        return id
    }

    // The ciphertext comparison also fences a concurrent reauthorization of this connection.
    fun claimRefresh(connection: LinkedAccount): LinkedAccount? = dsl
        .fetchOne(
            """
        UPDATE linked_account SET refresh_lease_id = uuidv7(),
            refresh_lease_until = statement_timestamp() + (? * INTERVAL '1 millisecond')
        WHERE id = ? AND user_id = ? AND credentials = ?
            AND authorization_generation = ? AND NOT reauthorization_required
            AND (refresh_lease_until IS NULL OR refresh_lease_until <= statement_timestamp())
        RETURNING *
    """,
            settings.refreshLease.toMillis(),
            connection.id,
            connection.userId,
            connection.credentials,
            connection.authorizationGeneration,
        )?.into(LINKED_ACCOUNT)
        ?.snapshot()

    fun saveRefreshed(connection: LinkedAccount, credentials: ByteArray) {
        val changed =
            dsl
                .update(LINKED_ACCOUNT)
                .set(LINKED_ACCOUNT.CREDENTIALS, credentials)
                .setNull(LINKED_ACCOUNT.REFRESH_LEASE_ID)
                .setNull(LINKED_ACCOUNT.REFRESH_LEASE_UNTIL)
                .where(
                    LINKED_ACCOUNT.ID
                        .eq(connection.id)
                        .and(LINKED_ACCOUNT.REFRESH_LEASE_ID.eq(connection.refreshLeaseId))
                        .and(LINKED_ACCOUNT.REFRESH_LEASE_UNTIL.gt(databaseTimestamp()))
                        .and(LINKED_ACCOUNT.CREDENTIALS.eq(connection.credentials)),
                ).execute()
        if (changed != 1) {
            throw ConnectionBusyException()
        }
    }

    fun releaseRefresh(connection: LinkedAccount) {
        dsl
            .update(LINKED_ACCOUNT)
            .setNull(LINKED_ACCOUNT.REFRESH_LEASE_ID)
            .setNull(LINKED_ACCOUNT.REFRESH_LEASE_UNTIL)
            .where(
                LINKED_ACCOUNT.ID
                    .eq(connection.id)
                    .and(LINKED_ACCOUNT.REFRESH_LEASE_ID.eq(connection.refreshLeaseId)),
            ).execute()
    }
}

// ===== MaintenanceActivities.kt =====
private val maintenanceActivitiesLogger = KotlinLogging.logger("vault.medialibrary.MaintenanceActivities")

@ActivityInterface
interface MaintenanceActivities {
    fun purgeExpiredAuthorizations(): Int

    fun purgeStaleEntries(batchSize: Int): Int
}

@Component("maintenanceActivities")
internal class MaintenanceActivitiesImpl(
    private val authorizations: AccountAuthorizationRepository,
    private val cleanup: InventoryCleanup,
) : MaintenanceActivities {
    override fun purgeExpiredAuthorizations(): Int {
        val removed = authorizations.deleteExpired()
        if (removed > 0) {
            maintenanceActivitiesLogger.atInfo {
                message = "Expired device authorizations purged"
                payload = mapOf("count" to removed)
            }
        }
        return removed
    }

    override fun purgeStaleEntries(batchSize: Int): Int {
        val removed = cleanup.purgeStaleEntries(batchSize)
        if (removed > 0) {
            maintenanceActivitiesLogger.atInfo {
                message = "Stale inventory entries purged"
                payload = mapOf("count" to removed)
            }
        }
        return removed
    }
}

// ===== MaintenanceScheduleRegistrar.kt =====
private val EMPTY_SCHEDULE_OPTIONS: ScheduleOptions =
    ScheduleOptions.newBuilder().build()

private val SKIP_OVERLAP_SCHEDULE_POLICY: SchedulePolicy =
    SchedulePolicy
        .newBuilder()
        .setOverlap(ScheduleOverlapPolicy.SCHEDULE_OVERLAP_POLICY_SKIP)
        .build()

private val maintenanceScheduleRegistrarLogger = KotlinLogging.logger("vault.medialibrary.MaintenanceScheduleRegistrar")

/** Registers and reconciles Temporal Schedules owned by the worker fleet. */
@Component
@EnableScheduling
@ConditionalOnProperty(name = ["spring.temporal.start-workers"], havingValue = "true", matchIfMissing = true)
internal class MaintenanceScheduleRegistrar(
    private val scheduleClient: ScheduleClient,
    private val scheduler: TaskScheduler,
    private val settings: SyncProperties,
) {
    @EventListener(ApplicationReadyEvent::class)
    fun ensureSchedules() {
        try {
            reconcile()
        } catch (error: RuntimeException) {
            val code = Status.fromThrowable(error).code
            when (code) {
                Status.Code.UNAVAILABLE, Status.Code.DEADLINE_EXCEEDED, Status.Code.RESOURCE_EXHAUSTED -> {
                    maintenanceScheduleRegistrarLogger.warn {
                        "Temporal maintenance schedules unavailable ($code). Retrying in one minute."
                    }
                    scheduler.schedule(::ensureSchedules, scheduler.clock.instant().plusSeconds(60))
                }

                else -> throw error
            }
        }
    }

    private fun reconcile() {
        ensureSchedule(
            scheduleId = EXPIRED_AUTHORIZATIONS_SCHEDULE_ID,
            desired =
            schedule(
                workflowType = MaintenanceWorkflow::class.java,
                workflowId = EXPIRED_AUTHORIZATIONS_WORKFLOW_ID,
                interval = settings.cleanupInterval,
            ),
            interval = settings.cleanupInterval,
        )
        ensureSchedule(
            scheduleId = STALE_ENTRIES_SCHEDULE_ID,
            desired =
            schedule(
                workflowType = StaleEntryPurgeWorkflow::class.java,
                workflowId = STALE_ENTRIES_WORKFLOW_ID,
                interval = settings.staleEntryCleanupInterval,
            ),
            interval = settings.staleEntryCleanupInterval,
        )
    }

    private fun ensureSchedule(scheduleId: String, desired: Schedule, interval: Duration) {
        try {
            scheduleClient.createSchedule(
                scheduleId,
                desired,
                EMPTY_SCHEDULE_OPTIONS,
            )
        } catch (_: ScheduleAlreadyRunningException) {
            scheduleClient.getHandle(scheduleId).update { input ->
                ScheduleUpdate(
                    Schedule
                        .newBuilder(input.description.schedule)
                        .setAction(desired.action)
                        .setSpec(desired.spec)
                        .setPolicy(desired.policy)
                        .build(),
                )
            }
        }
        maintenanceScheduleRegistrarLogger.atInfo {
            message = "Temporal maintenance schedule ensured"
            payload =
                mapOf(
                    "scheduleId" to scheduleId,
                    "interval" to interval.toString(),
                    "taskQueue" to settings.taskQueue,
                )
        }
    }

    private fun schedule(workflowType: Class<*>, workflowId: String, interval: Duration): Schedule = Schedule
        .newBuilder()
        .setAction(
            ScheduleActionStartWorkflow
                .newBuilder()
                .setWorkflowType(workflowType)
                .apply {
                    if (workflowType == StaleEntryPurgeWorkflow::class.java) {
                        setArguments(0)
                    }
                }.setOptions(scheduledWorkflowOptions(workflowId, settings.taskQueue))
                .build(),
        ).setSpec(
            ScheduleSpec
                .newBuilder()
                .setIntervals(listOf(ScheduleIntervalSpec(interval)))
                .setJitter(settings.cleanupJitter)
                .build(),
        ).setPolicy(SKIP_OVERLAP_SCHEDULE_POLICY)
        .build()
}

// ===== MaintenanceWorkflow.kt =====
internal const val EXPIRED_AUTHORIZATIONS_SCHEDULE_ID =
    "media-library/maintenance/purge-expired-authorizations"
internal const val EXPIRED_AUTHORIZATIONS_WORKFLOW_ID =
    "media-library/maintenance/purge-expired-authorizations"
internal const val STALE_ENTRIES_SCHEDULE_ID =
    "media-library/maintenance/purge-stale-entries"
internal const val STALE_ENTRIES_WORKFLOW_ID =
    "media-library/maintenance/purge-stale-entries"

@WorkflowInterface
interface MaintenanceWorkflow {
    @WorkflowMethod
    fun purgeExpiredAuthorizations(): Int
}

class MaintenanceWorkflowImpl : MaintenanceWorkflow {
    private val operations: MaintenanceActivities =
        Workflow.newActivityStub(MaintenanceActivities::class.java, MAINTENANCE_ACTIVITY_OPTIONS)

    override fun purgeExpiredAuthorizations(): Int = operations.purgeExpiredAuthorizations()
}

@WorkflowInterface
interface StaleEntryPurgeWorkflow {
    @WorkflowMethod
    fun purgeStaleEntries(previouslyDeleted: Int = 0): Int
}

class StaleEntryPurgeWorkflowImpl : StaleEntryPurgeWorkflow {
    private val operations: MaintenanceActivities =
        Workflow.newActivityStub(MaintenanceActivities::class.java, STALE_ENTRY_PURGE_ACTIVITY_OPTIONS)

    override fun purgeStaleEntries(previouslyDeleted: Int): Int {
        val batchSize = 500
        var total = previouslyDeleted
        while (true) {
            val deleted = operations.purgeStaleEntries(batchSize)
            total += deleted
            if (deleted < batchSize) {
                return total
            }
            if (Workflow.getInfo().isContinueAsNewSuggested) {
                Workflow.continueAsNew(total)
            }
        }
    }
}

// ===== MediaController.kt =====
data class UpdateWatchStatusRequest(val status: WatchStatusUpdate)

@RestController
@RequestMapping("/api/media")
class MediaController(
    private val media: LibraryQueries,
    private val enrichment: MediaEnrichmentService,
    private val resolver: MediaResolveService,
    private val watchStatusWriter: WatchStatusWriter,
) {
    @GetMapping("/{id}")
    fun getMedia(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
    ): MediaDetail = media.detail(principal.userId, id)

    @GetMapping("/{id}/enrichment")
    fun getMediaEnrichment(
        @PathVariable
        id: UUID,
    ): MediaEnrichment = enrichment.getEnrichment(id)

    @PostMapping("/resolve")
    fun resolveMedia(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @RequestBody
        request: MediaResolveRequest,
    ): MediaResolveResponse = resolver.resolve(principal.userId, request)

    @PutMapping("/{id}/watch-status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun updateWatchStatus(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @PathVariable
        id: UUID,
        @RequestBody
        request: UpdateWatchStatusRequest,
    ) {
        watchStatusWriter.updateMovieStatus(principal.userId, id, request.status)
    }
}

// ===== MediaDetail.kt =====
data class MediaExternalIds(
    val simklId: Long? = null,
    val simklSlug: String? = null,
    val simklUrl: URI? = null,
    val tmdbId: Long? = null,
    val imdbId: String? = null,
)

data class MediaDetail(
    val id: UUID,
    val type: MediaType,
    val title: String,
    val year: Int? = null,
    val overview: String? = null,
    val director: String? = null,
    val certification: String? = null,
    val releasedDate: LocalDate? = null,
    val runtimeMinutes: Int? = null,
    val genres: List<String> = emptyList(),
    val backdropUrl: URI? = null,
    val posterUrl: URI? = null,
    val logoUrl: URI? = null,
    val youtubeTrailerKey: String? = null,
    val watchStatus: WatchStatus = WatchStatus.NONE,
    val externalIds: MediaExternalIds = MediaExternalIds(),
    val entries: List<LibraryCopy> = emptyList(),
) {
    val watched: Boolean get() = watchStatus == WatchStatus.WATCHED
}

// ===== MediaEnrichmentService.kt =====
data class RecommendedMovie(
    val simklId: Long,
    val slug: String?,
    val title: String,
    val year: Int?,
    val backdropUrl: String?,
    val logoUrl: String?,
)

data class RelatedMovies(
    val recommendations: List<RecommendedMovie> = emptyList(),
    val similar: List<RecommendedMovie> = emptyList(),
)

private val ENRICHMENT_TTL: Duration = Duration.ofHours(12)
private const val MAX_CACHE_ENTRIES = 2_000
private const val DEFAULT_CAST_LIMIT = 15
private const val DEFAULT_SIMILAR_LIMIT = 12

data class MediaEnrichment(
    val cast: List<CastMember> = emptyList(),
    val recommendations: List<RecommendedMovie> = emptyList(),
    val similar: List<RecommendedMovie> = emptyList(),
)

@Service
class MediaEnrichmentService(
    private val media: LibraryQueries,
    private val enricher: MovieLookup,
    private val catalog: TmdbClient,
) {
    private val log = LoggerFactory.getLogger(MediaEnrichmentService::class.java)
    private val cache = ConcurrentHashMap<UUID, CachedEnrichment>()

    fun getEnrichment(mediaId: UUID): MediaEnrichment {
        val externalIds = media.findExternalIds(mediaId) ?: throw LibraryMovieNotFoundException()
        val now = Instant.now()
        val cached = cache[mediaId]
        if (cached != null && now.isBefore(cached.expiresAt)) {
            return cached.value
        }

        val (castResult, relatedResult) =
            Executors.newVirtualThreadPerTaskExecutor().use { executor ->
                val castFuture =
                    executor.submit(
                        Callable {
                            val tmdbId = externalIds.tmdbId ?: return@Callable Result.success(emptyList())
                            runCatching { catalog.movieCast(tmdbId, DEFAULT_CAST_LIMIT) }
                                .onFailure {
                                    log.warn(
                                        "Failed fetching TMDB cast for media={} tmdbId={} failure={}",
                                        mediaId,
                                        tmdbId,
                                        it.javaClass.simpleName,
                                    )
                                }
                        },
                    )
                val relatedFuture =
                    executor.submit(
                        Callable {
                            val simklId = externalIds.simklId ?: return@Callable Result.success(RelatedMovies())
                            runCatching { enricher.movieRelated(simklId, DEFAULT_SIMILAR_LIMIT) }
                                .onFailure {
                                    log.warn(
                                        "Failed fetching Simkl related movies for media={} simklId={} failure={}",
                                        mediaId,
                                        simklId,
                                        it.javaClass.simpleName,
                                    )
                                }
                        },
                    )
                castFuture.get() to relatedFuture.get()
            }

        val related = relatedResult.getOrDefault(RelatedMovies())
        val enrichment =
            MediaEnrichment(
                cast = castResult.getOrDefault(emptyList()),
                recommendations = related.recommendations,
                similar = related.similar,
            )
        if (castResult.isSuccess && relatedResult.isSuccess) {
            putCache(mediaId, enrichment, now.plus(ENRICHMENT_TTL))
        }
        return enrichment
    }

    private fun putCache(mediaId: UUID, value: MediaEnrichment, expiresAt: Instant) {
        if (cache.size >= MAX_CACHE_ENTRIES) {
            val now = Instant.now()
            cache.entries.removeIf { now.isAfter(it.value.expiresAt) }
            if (cache.size >= MAX_CACHE_ENTRIES) {
                cache.clear()
            }
        }
        cache[mediaId] = CachedEnrichment(value, expiresAt)
    }

    private data class CachedEnrichment(
        val value: MediaEnrichment,
        val expiresAt: Instant,
    )
}

// ===== MediaLibraryApplication.kt =====
@SpringBootApplication(exclude = [UserDetailsServiceAutoConfiguration::class])
@ConfigurationPropertiesScan
class MediaLibraryApplication {
    @Bean
    fun clock(): Clock = Clock.systemUTC()
}

fun main(args: Array<String>) {
    runApplication<MediaLibraryApplication>(*args)
}

// ===== MediaResolveService.kt =====
private const val MAX_RESOLVES_PER_MINUTE = 20
private val RESOLVE_RATE_WINDOW: Duration = Duration.ofMinutes(1)
data class MediaResolveRequest(
    val provider: String,
    val type: String = "movie",
    val externalId: String,
)

data class MediaResolveResponse(val mediaId: UUID)

@Service
class MediaResolveService(
    private val catalog: MovieCatalog,
    private val lookup: MovieLookup,
    private val tmdb: TmdbClient,
) {
    private val userWindows = ConcurrentHashMap<UUID, MutableList<Instant>>()

    fun resolve(userId: UUID, request: MediaResolveRequest): MediaResolveResponse {
        val value = request.externalId.trim()
        val number = value.toLongOrNull()?.takeIf { it > 0 }
        val id = when (request.provider.trim().lowercase()) {
            "tmdb" -> number?.let { ExternalMovieId.Tmdb(it) }
            "simkl" -> number?.let { ExternalMovieId.Simkl(it) }
            "imdb" -> ExternalMovieId.imdbOrNull(value.takeIf { it.length <= 17 })
            else -> null
        }
        if (id == null || !request.type.trim().equals("movie", ignoreCase = true)) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid movie identifier")
        }
        catalog.find(id)?.let { return MediaResolveResponse(it) }
        enforceRateLimit(userId)
        val movie = when (id) {
            is ExternalMovieId.Tmdb -> lookup.byTmdb(id.id) ?: tmdb.movie(id.id).contribution()
            else -> lookup.find(id) ?: throw LibraryMovieNotFoundException()
        }
        return MediaResolveResponse(catalog.contribute(movie))
    }

    private fun enforceRateLimit(userId: UUID) {
        val now = Instant.now()
        val cutoff = now.minus(RESOLVE_RATE_WINDOW)
        val window = userWindows.computeIfAbsent(userId) { mutableListOf() }
        synchronized(window) {
            window.removeIf { it.isBefore(cutoff) }
            if (window.size >= MAX_RESOLVES_PER_MINUTE) {
                throw ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many media resolve requests")
            }
            window.add(now)
        }
    }
}

// ===== ModelResponseValidator.kt =====
private val REJECTED_FINISH_CATEGORIES =
    setOf(
        FinishReasonCategory.TRUNCATED,
        FinishReasonCategory.FILTERED,
        FinishReasonCategory.OTHER,
    )
private val REJECTED_RESPONSE_STATUSES = setOf("incomplete", "failed")

fun interface ModelResponseValidator {
    fun validate(response: ChatResponse)
}

@Component
class PortableModelResponseValidator : ModelResponseValidator {
    override fun validate(response: ChatResponse) {
        val category = response.result?.metadata?.finishReasonCategory
        if (category in REJECTED_FINISH_CATEGORIES) {
            throw IdentificationRejectedException("Model response did not complete successfully")
        }
    }
}

@Component
@ConditionalOnProperty(name = ["spring.ai.model.chat"], havingValue = "openai", matchIfMissing = true)
class OpenAiModelResponseValidator : ModelResponseValidator {
    override fun validate(response: ChatResponse) {
        val metadata = response.result?.metadata
        val status = response.metadata.get<String>(OpenAiResponsesMetadata.STATUS)
            ?: metadata?.get<String>(OpenAiResponsesMetadata.STATUS)
        if (status in REJECTED_RESPONSE_STATUSES ||
            !metadata?.get<String>(OpenAiResponsesMetadata.REFUSAL).isNullOrBlank()
        ) {
            throw IdentificationRejectedException("Model response did not complete successfully")
        }
    }
}

// ===== MovieCatalog.kt =====
@Repository
class MovieCatalog(
    private val dsl: DSLContext,
    mapper: JsonMapper,
) {
    private val identities = MovieIdentityRepository(dsl)
    private val metadata = MovieMetadataRepository(dsl, mapper)

    fun find(id: ExternalMovieId): UUID? = dsl
        .select(MEDIA_EXTERNAL_ID.MEDIA_ID)
        .from(MEDIA_EXTERNAL_ID)
        .where(MEDIA_EXTERNAL_ID.SOURCE.eq(id.namespace.code))
        .and(MEDIA_EXTERNAL_ID.EXTERNAL_ID.eq(id.value))
        .fetchOne(MEDIA_EXTERNAL_ID.MEDIA_ID)

    /** Call in the acceptance transaction so a concurrent merge cannot remove the selected movie. */
    @Transactional(propagation = Propagation.MANDATORY)
    fun currentTmdbMovie(id: ExternalMovieId.Tmdb, version: Int): UUID? = metadata.currentTmdbMovie(id, version)

    @Transactional
    fun contribute(movie: MovieContribution): UUID {
        val locked = identities.lock(movie.identifiers)
        val matches = if (locked.isEmpty()) {
            emptyList()
        } else {
            identities.resolve(movie.identifiers)
        }
        return save(movie, matches)
    }

    /** Lock the union once. Optional artwork cannot override or prevent an authoritative TMDB match. */
    @Transactional
    fun contributeIdentified(movie: MovieContribution, supplemental: MovieContribution?): UUID {
        require(movie.source == MetadataSource.TMDB)
        if (supplemental == null) {
            return contribute(movie)
        }
        require(supplemental.source == MetadataSource.SIMKL)
        require(movie.identifiers.any { it is ExternalMovieId.Tmdb && it in supplemental.identifiers })
        val combined = (movie.identifiers + supplemental.identifiers).distinct()
        if (combined.distinctBy { it.namespace }.size != combined.size) {
            return contribute(movie)
        }
        identities.lock(combined)
        val matches = try {
            identities.resolve(combined)
        } catch (_: MovieConflictException) {
            // Recheck the primary evidence alone. A conflict in that evidence still fails closed.
            return save(movie, identities.resolve(movie.identifiers))
        }
        val id = save(movie, matches)
        return save(supplemental, listOf(id))
    }

    /** Independent source rows. A null result means contradictory evidence, never a database failure. */
    @Transactional
    fun contributeBatch(movies: List<MovieContribution>): List<UUID?> {
        val identifiers = movies.flatMap { it.identifiers }
        val repeated = identifiers
            .groupingBy { it }
            .eachCount()
            .filterValues { it > 1 }
            .keys
        val locked = identities.lock(identifiers)
        val unchanged = metadata.unchangedListMovies(locked, movies)
        return movies.map { movie ->
            // A membership list must contain distinct movies. Neither row wins by arriving first.
            if (movie.identifiers.any { it in repeated }) {
                return@map null
            }
            if (locked.isEmpty()) {
                return@map save(movie, emptyList())
            }
            unchanged[movie]?.let { return@map it }
            val matches = try {
                identities.resolve(movie.identifiers)
            } catch (_: MovieConflictException) {
                return@map null
            }
            save(movie, matches)
        }
    }

    private fun save(movie: MovieContribution, matches: List<UUID>): UUID {
        val id = matches.firstOrNull() ?: identities.create()
        metadata.apply(id, matches, movie)
        for (duplicate in matches.drop(1)) {
            identities.merge(id, duplicate)
        }
        identities.attach(id, movie.identifiers, movie.simklSlug)
        return id
    }
}

// ===== MovieChanges.kt =====
internal enum class MovieChanges { INITIAL, STATUSES, REMOVALS, BOTH, NONE }

// Simkl's date_from excludes removals. Ratings and playback alone need no watch status work.
internal fun SimklActivities.changesSince(previous: SimklActivities?): MovieChanges {
    if (previous == null) {
        return MovieChanges.INITIAL
    }
    fun advanced(before: String?, after: String?): Boolean {
        if (before == after) {
            return false
        }
        if (before == null) {
            return true
        }
        if (after == null || OffsetDateTime.parse(after).isBefore(OffsetDateTime.parse(before))) {
            throw SimklUpstreamException("Simkl activity moved backwards", retryable = true)
        }
        return true
    }
    val changed = advanced(previous.all, all)
    val moviesChanged = advanced(previous.moviesAll, moviesAll)
    val statuses = listOf(
        advanced(previous.planned, planned),
        advanced(previous.completed, completed),
        advanced(previous.dropped, dropped),
    ).any { it }
    val removals = advanced(previous.removed, removed)
    if ((!changed && moviesChanged) || (!moviesChanged && (statuses || removals))) {
        throw SimklUpstreamException("Inconsistent Simkl activity snapshot", retryable = true)
    }
    return when {
        !statuses && !removals -> MovieChanges.NONE
        previous.all == null -> MovieChanges.INITIAL
        statuses && removals -> MovieChanges.BOTH
        removals -> MovieChanges.REMOVALS
        else -> MovieChanges.STATUSES
    }
}

// ===== MovieContribution.kt =====

/** The list of identifiers describes one movie. The slug is a locator only. */
class MovieContribution(
    val source: MetadataSource,
    identifiers: Collection<ExternalMovieId>,
    val metadata: MovieMetadata = MovieMetadata(),
    val simklSlug: String? = null,
    val schemaVersion: Int? = null,
) {
    val identifiers = identifiers.distinct()

    init {
        require(this.identifiers.isNotEmpty()) { "A movie requires an identifier" }
        require(this.identifiers.distinctBy { it.namespace }.size == this.identifiers.size) {
            "Conflicting movie identifiers in one namespace"
        }
        require(
            simklSlug == null ||
                (source != MetadataSource.TMDB && this.identifiers.any { it.namespace == MovieIdNamespace.SIMKL }),
        )
        require(schemaVersion == null || schemaVersion > 0)
    }
}

enum class MetadataSource(val code: String) {
    TMDB("tmdb"),
    SIMKL("simkl"),
    SIMKL_LIST("simkl_list"),
}

// ===== MovieIdentityRepository.kt =====
// Survivor selection is independent of which source supplied a movie's metadata.
private val MATCH_PRIORITY = listOf(MovieIdNamespace.TMDB, MovieIdNamespace.SIMKL, MovieIdNamespace.IMDB)
    .map { it.code }

internal class MovieIdentityRepository(private val dsl: DSLContext) {
    /** Acquire the entire batch's identifier locks before taking movie locks, regardless of input order. */
    fun lock(refs: Collection<ExternalMovieId>): Set<UUID> {
        if (refs.isEmpty()) {
            return emptySet()
        }
        val keys = refs.map { "${it.namespace.code}:${it.value}" }.distinct()
        dsl.execute(
            "SELECT pg_advisory_xact_lock(hashtextextended(k, 0)) FROM unnest(?::text[]) AS keys(k) ORDER BY k COLLATE \"C\"",
            keys.toTypedArray(),
        )
        val ids = refs.chunked(1000).flatMap(::matches).toSet()
        if (ids.isEmpty()) {
            return emptySet()
        }
        val locked = dsl
            .select(MEDIA.ID)
            .from(MEDIA)
            .where(MEDIA.ID.eq(DSL.any(DSL.value(ids.toTypedArray()))))
            .orderBy(MEDIA.ID)
            .forUpdate()
            .fetch()
        if (locked.size != ids.size) {
            throw TransientDataAccessResourceException("Movie identity changed during reconciliation")
        }
        return ids
    }

    private fun matches(refs: Collection<ExternalMovieId>): List<UUID> {
        val ext = MEDIA_EXTERNAL_ID
        return dsl
            .select(ext.SOURCE, ext.MEDIA_ID)
            .from(ext)
            .where(row(ext.SOURCE, ext.EXTERNAL_ID).`in`(refs.map { row(it.namespace.code, it.value) }))
            .fetch()
            .sortedBy { MATCH_PRIORITY.indexOf(it.value1()) }
            .map { requireNotNull(it.value2()) }
            .distinct()
    }

    fun resolve(refs: List<ExternalMovieId>): List<UUID> {
        val ids = matches(refs)
        if (ids.isEmpty()) {
            return ids
        }
        val expected = refs.associate { it.namespace.code to it.value }.toMutableMap()
        val ext = MEDIA_EXTERNAL_ID
        dsl
            .select(ext.SOURCE, ext.EXTERNAL_ID)
            .from(ext)
            .where(ext.MEDIA_ID.`in`(ids))
            .fetch()
            .forEach {
                val namespace = requireNotNull(it.value1())
                val id = requireNotNull(it.value2())
                val previous = expected.put(namespace, id)
                if (previous != null && previous != id) {
                    throw MovieIdentityConflictException(namespace)
                }
            }
        if (ids.size > 1) {
            checkWatchHistory(ids)
        }
        return ids
    }

    private fun checkWatchHistory(ids: List<UUID>) {
        val status = WATCH_STATUS
        val rows = dsl
            .select(status.ACCOUNT_ID, status.STATUS, status.ADDED_AT, status.WATCHED_AT)
            .from(status)
            .where(status.MEDIA_ID.`in`(ids))
            .orderBy(status.ACCOUNT_ID, status.MEDIA_ID)
            .forUpdate()
            .fetch()
        // A watch date and a date added are not revisions. Never rank these as last-write timestamps.
        if (rows.groupBy { it.value1() }.values.any { history -> history.any { it != history.first() } }) {
            throw MovieWatchConflictException()
        }
    }

    fun create(): UUID = requireNotNull(
        dsl
            .insertInto(MEDIA)
            .set(MEDIA.TYPE, "movie")
            .set(MEDIA.TITLE, "Untitled")
            .returningResult(MEDIA.ID)
            .fetchSingle(MEDIA.ID),
    )

    fun merge(primaryId: UUID, duplicateId: UUID) {
        // Re-point entry_identification rows.
        dsl
            .update(ENTRY_IDENTIFICATION)
            .set(ENTRY_IDENTIFICATION.MEDIA_ID, primaryId)
            .where(ENTRY_IDENTIFICATION.MEDIA_ID.eq(duplicateId))
            .execute()

        // Re-point watch_status rows (drop duplicate if the same account already tracks primaryId).
        dsl
            .deleteFrom(WATCH_STATUS)
            .where(
                WATCH_STATUS.MEDIA_ID
                    .eq(duplicateId)
                    .and(
                        WATCH_STATUS.ACCOUNT_ID.`in`(
                            dsl
                                .select(WATCH_STATUS.ACCOUNT_ID)
                                .from(WATCH_STATUS)
                                .where(WATCH_STATUS.MEDIA_ID.eq(primaryId)),
                        ),
                    ),
            ).execute()
        dsl
            .update(WATCH_STATUS)
            .set(WATCH_STATUS.MEDIA_ID, primaryId)
            .where(WATCH_STATUS.MEDIA_ID.eq(duplicateId))
            .execute()

        // Conflicting namespaces were rejected before writes. Unique IDs can move intact.
        dsl
            .update(MEDIA_EXTERNAL_ID)
            .set(MEDIA_EXTERNAL_ID.MEDIA_ID, primaryId)
            .where(MEDIA_EXTERNAL_ID.MEDIA_ID.eq(duplicateId))
            .execute()
        dsl.deleteFrom(MEDIA).where(MEDIA.ID.eq(duplicateId)).execute()
    }

    fun attach(mediaId: UUID, refs: List<ExternalMovieId>, simklSlug: String?) {
        val ext = MEDIA_EXTERNAL_ID
        val slug = simklSlug?.trim()?.takeIf(String::isNotEmpty)
        val rows = refs.map { ref ->
            val urlSlug = slug?.takeIf { ref.namespace == MovieIdNamespace.SIMKL }
            row(mediaId, ref.namespace.code, ref.value, urlSlug)
        }
        // resolve already checked the identifiers. A missing slug must never clear a known one.
        dsl
            .insertInto(ext, ext.MEDIA_ID, ext.SOURCE, ext.EXTERNAL_ID, ext.SLUG)
            .valuesOfRows(rows)
            .onConflict(ext.MEDIA_ID, ext.SOURCE)
            .doUpdate()
            .set(ext.SLUG, excluded(ext.SLUG))
            .where(excluded(ext.SLUG).isNotNull.and(ext.SLUG.isDistinctFrom(excluded(ext.SLUG))))
            .execute()
    }
}

// ===== MovieLookup.kt =====
@Service
class MovieLookup(
    private val settings: SimklProperties,
    private val lookup: SimklLookup,
    private val client: SimklCatalogClient,
) : MovieEnrichment {
    override fun byTmdb(id: Long): MovieContribution? = try {
        find(ExternalMovieId.Tmdb(id))
    } catch (_: RuntimeException) {
        // Supplemental artwork must never invalidate a verified TMDB match.
        null
    }

    fun find(id: ExternalMovieId): MovieContribution? {
        if (!settings.configured) {
            return null
        }
        val simklId = when (id) {
            is ExternalMovieId.Simkl -> id.id
            is ExternalMovieId.Imdb -> lookup.byImdb(id.id)
            is ExternalMovieId.Tmdb -> lookup.byTmdb(id.id)
        } ?: return null
        val movie = client.fetchMovieDetail(simklId)?.contribution() ?: return null
        if (movie.identifiers.any { it.namespace == id.namespace && it != id }) {
            throw MovieIdentityConflictException(id.namespace.code)
        }
        return MovieContribution(
            movie.source,
            movie.identifiers + id,
            movie.metadata,
            movie.simklSlug,
            movie.schemaVersion,
        )
    }

    fun movieRelated(id: Long, limit: Int): RelatedMovies {
        if (!settings.configured) {
            return RelatedMovies()
        }
        val movie = client.fetchMovieDetail(id) ?: return RelatedMovies()
        fun convert(item: SimklRecommendedMovie) = RecommendedMovie(
            item.simklId,
            item.slug,
            item.title,
            item.year,
            SimklMovieUrls.backdrop(item.fanartPath),
            SimklMovieUrls.logo(item.logoPath),
        )
        return RelatedMovies(movie.recommendations.take(limit).map(::convert), movie.similar.take(limit).map(::convert))
    }
}

// ===== MovieMetadata.kt =====

/** A normalized source snapshot. Omitted and empty fields never erase a known value. */
data class MovieMetadata(
    val title: String? = null,
    val year: Int? = null,
    val releasedDate: LocalDate? = null,
    val runtimeMinutes: Int? = null,
    val director: String? = null,
    val genres: List<String>? = null,
    val overview: String? = null,
    val originalLanguage: String? = null,
    val country: String? = null,
    val certification: String? = null,
    val backdropUrl: String? = null,
    val posterUrl: String? = null,
    val logoUrl: String? = null,
    val youtubeTrailerKey: String? = null,
) {
    internal fun withFallback(other: MovieMetadata) = MovieMetadata(
        title = title.present() ?: other.title,
        year = year ?: other.year,
        releasedDate = releasedDate ?: other.releasedDate,
        runtimeMinutes = runtimeMinutes?.takeIf { it > 0 } ?: other.runtimeMinutes,
        director = director.present() ?: other.director,
        genres = genres?.filter(String::isNotBlank)?.ifEmpty { null } ?: other.genres,
        overview = overview.present() ?: other.overview,
        originalLanguage = originalLanguage.present() ?: other.originalLanguage,
        country = country.present() ?: other.country,
        certification = certification.present() ?: other.certification,
        backdropUrl = backdropUrl.present() ?: other.backdropUrl,
        posterUrl = posterUrl.present() ?: other.posterUrl,
        logoUrl = logoUrl.present() ?: other.logoUrl,
        youtubeTrailerKey = youtubeTrailerKey.present() ?: other.youtubeTrailerKey,
    )
}

private fun String?.present() = this?.trim()?.takeIf(String::isNotEmpty)

// A list response is less complete than a detail response.
internal fun resolveMetadata(sources: Map<String, MovieMetadata>): MovieMetadata {
    val fallback = sources["legacy"] ?: MovieMetadata()
    val list = sources[MetadataSource.SIMKL_LIST.code]?.withFallback(fallback) ?: fallback
    val details = sources[MetadataSource.SIMKL.code]?.withFallback(list) ?: list
    val resolved = sources[MetadataSource.TMDB.code]?.withFallback(details) ?: details
    return resolved
}

// ===== MovieMetadataRepository.kt =====
private data class Snapshot(
    val version: Int,
    val syncedAt: OffsetDateTime?,
    val fields: MovieMetadata,
)

/** Runs with all matching movies locked. Older schema versions cannot overwrite newer snapshots. */
internal class MovieMetadataRepository(
    private val dsl: DSLContext,
    private val mapper: JsonMapper,
) {
    // Status-only deltas often repeat a whole list. Only skip exact, independent list contributions.
    // Detail snapshots still record their own freshness even when the metadata is identical.
    fun unchangedListMovies(locked: Set<UUID>, movies: List<MovieContribution>): Map<MovieContribution, UUID> {
        // A shared identifier would already be rejected by the batch. Require a Simkl ID
        // on every row so another row cannot merge away a cached match via an alias.
        if (locked.isEmpty() || movies.any { movie ->
                movie.source != MetadataSource.SIMKL_LIST ||
                    movie.identifiers.none { it.namespace == MovieIdNamespace.SIMKL }
            }
        ) {
            return emptyMap()
        }
        val ext = MEDIA_EXTERNAL_ID
        val sync = MEDIA_METADATA_SYNC
        val rows = dsl
            .select(ext.MEDIA_ID, ext.SOURCE, ext.EXTERNAL_ID, ext.SLUG, sync.METADATA, sync.SCHEMA_VERSION)
            .from(ext)
            .join(sync)
            .on(sync.MEDIA_ID.eq(ext.MEDIA_ID).and(sync.SOURCE.eq(MetadataSource.SIMKL_LIST.code)))
            .where(ext.MEDIA_ID.eq(DSL.any(value(locked.toTypedArray()))))
            .fetch()
            .associateBy { it[ext.SOURCE] to it[ext.EXTERNAL_ID] }

        return buildMap {
            for (movie in movies) {
                val simkl = movie.identifiers.find { it.namespace == MovieIdNamespace.SIMKL } ?: continue
                val saved = rows[simkl.namespace.code to simkl.value] ?: continue
                val id = requireNotNull(saved[ext.MEDIA_ID])
                if (movie.identifiers.any { rows[it.namespace.code to it.value]?.get(ext.MEDIA_ID) != id }) {
                    continue
                }
                val slug = movie.simklSlug?.trim()?.takeIf(String::isNotEmpty)
                if (slug != null && slug != saved[ext.SLUG]) {
                    continue
                }
                val previous = mapper.readValue(requireNotNull(saved[sync.METADATA]).data(), MovieMetadata::class.java)
                if (saved[sync.SCHEMA_VERSION] == (movie.schemaVersion ?: 0) &&
                    movie.metadata.withFallback(previous) == previous
                ) {
                    put(movie, id)
                }
            }
        }
    }

    fun currentTmdbMovie(id: ExternalMovieId.Tmdb, version: Int): UUID? {
        val ref = MEDIA_EXTERNAL_ID
        val sync = MEDIA_METADATA_SYNC
        val row = dsl
            .select(MEDIA.ID, sync.METADATA)
            .from(MEDIA)
            .join(ref)
            .on(ref.MEDIA_ID.eq(MEDIA.ID))
            .join(sync)
            .on(sync.MEDIA_ID.eq(MEDIA.ID))
            .where(ref.SOURCE.eq(id.namespace.code))
            .and(ref.EXTERNAL_ID.eq(id.value))
            .and(sync.SOURCE.eq(MetadataSource.TMDB.code))
            .and(sync.SCHEMA_VERSION.ge(version))
            .forShare()
            .of(MEDIA)
            .fetchOne() ?: return null
        val fields = mapper.readValue(requireNotNull(row.value2()).data(), MovieMetadata::class.java)
        if (fields.title.isNullOrBlank() || fields.backdropUrl.isNullOrBlank()) {
            return null
        }
        return row.value1()
    }

    fun apply(id: UUID, matches: List<UUID>, movie: MovieContribution) {
        val snapshots = load(matches)
        val source = movie.source.code
        val previous = snapshots[source]
        val version = movie.schemaVersion ?: 0
        if (previous == null || version >= previous.version) {
            val fields = movie.metadata.withFallback(previous?.fields ?: MovieMetadata())
            snapshots[source] = Snapshot(version, null, fields)
        } else if (matches.size == 1) {
            return
        }
        for ((key, snapshot) in snapshots) {
            if (matches.size > 1 || key == source) {
                save(id, key, snapshot)
            }
        }
        val metadata = resolveMetadata(snapshots.mapValues { it.value.fields })
        val genres: Array<String?> = metadata.genres.orEmpty().toTypedArray()
        dsl
            .update(MEDIA)
            .set(MEDIA.TITLE, metadata.title ?: "Untitled")
            .set(MEDIA.YEAR, metadata.year)
            .set(MEDIA.RELEASED_DATE, metadata.releasedDate)
            .set(MEDIA.RUNTIME_MINUTES, metadata.runtimeMinutes)
            .set(MEDIA.DIRECTOR, metadata.director)
            .set(MEDIA.GENRES, genres)
            .set(MEDIA.OVERVIEW, metadata.overview)
            .set(MEDIA.ORIGINAL_LANGUAGE, metadata.originalLanguage)
            .set(MEDIA.COUNTRY, metadata.country)
            .set(MEDIA.CERTIFICATION, metadata.certification)
            .set(MEDIA.BACKDROP_URL, metadata.backdropUrl)
            .set(MEDIA.POSTER_URL, metadata.posterUrl)
            .set(MEDIA.LOGO_URL, metadata.logoUrl)
            .set(MEDIA.YOUTUBE_TRAILER_KEY, metadata.youtubeTrailerKey)
            .where(MEDIA.ID.eq(id))
            .execute()
    }

    private fun load(ids: List<UUID>): MutableMap<String, Snapshot> {
        val snapshots = mutableMapOf<String, Snapshot>()
        if (ids.isEmpty()) {
            return snapshots
        }
        val sync = MEDIA_METADATA_SYNC
        dsl
            .select(sync.SOURCE, sync.SCHEMA_VERSION, sync.SYNCED_AT, sync.METADATA)
            .from(sync)
            .where(sync.MEDIA_ID.`in`(ids))
            .orderBy(sync.SCHEMA_VERSION.desc(), sync.SYNCED_AT.desc(), sync.MEDIA_ID)
            .fetch()
            .forEach { row ->
                val source = requireNotNull(row[sync.SOURCE])
                val fields = mapper.readValue(requireNotNull(row[sync.METADATA]).data(), MovieMetadata::class.java)
                val best = snapshots[source]
                snapshots[source] = best?.copy(fields = best.fields.withFallback(fields))
                    ?: Snapshot(requireNotNull(row[sync.SCHEMA_VERSION]), requireNotNull(row[sync.SYNCED_AT]), fields)
            }
        return snapshots
    }

    private fun save(id: UUID, source: String, snapshot: Snapshot) {
        val sync = MEDIA_METADATA_SYNC
        dsl
            .insertInto(sync)
            .set(sync.MEDIA_ID, id)
            .set(sync.SOURCE, source)
            .set(sync.SCHEMA_VERSION, snapshot.version)
            .set(sync.SYNCED_AT, snapshot.syncedAt?.let { value(it) } ?: databaseTimestamp())
            .set(sync.METADATA, JSONB.jsonb(mapper.writeValueAsString(snapshot.fields)))
            .onConflict(sync.MEDIA_ID, sync.SOURCE)
            .doUpdate()
            .set(sync.SCHEMA_VERSION, excluded(sync.SCHEMA_VERSION))
            .set(sync.SYNCED_AT, excluded(sync.SYNCED_AT))
            .set(sync.METADATA, excluded(sync.METADATA))
            .execute()
    }
}

// ===== OutboundHttpConfiguration.kt =====
@ConfigurationProperties("app.http.outbound")
class OutboundHttpProperties(
    val poolName: String = "outbound",
    val maxIdleTime: Duration = Duration.ofSeconds(2),
) {
    init {
        require(poolName.isNotBlank()) { "app.http.outbound.pool-name must be nonblank" }
        require(!maxIdleTime.isNegative && !maxIdleTime.isZero) {
            "app.http.outbound.max-idle-time must be positive"
        }
    }
}

/** Shared connection pool for outbound provider HTTP clients (Real-Debrid, TMDB, model APIs). */
@Configuration(proxyBeanMethods = false)
class OutboundHttpConfiguration {
    // Providers silently close idle keep-alive sockets (Real-Debrid within a device-poll interval);
    // reusing one fails with "Connection prematurely closed BEFORE response". Evict them first.
    @Bean(destroyMethod = "dispose")
    fun outboundConnections(settings: OutboundHttpProperties): ConnectionProvider = ConnectionProvider
        .builder(settings.poolName)
        .maxIdleTime(settings.maxIdleTime)
        .build()

    @Bean
    fun clientHttpRequestFactoryBuilder(connections: ConnectionProvider): ClientHttpRequestFactoryBuilder<*> =
        ClientHttpRequestFactoryBuilder.reactor().withHttpClientFactory { HttpClient.create(connections) }
}

// ===== Pagination.kt =====
data class Items<T>(val items: List<T> = emptyList())

data class CursorPage<out T>(
    val items: List<T> = emptyList(),
    val nextCursor: String? = null,
)

class InvalidCursorException : RuntimeException("Invalid pagination cursor")

// ===== PlaybackController.kt =====
@RestController
internal class PlaybackController(private val playback: PlaybackService) {
    @PostMapping(
        "/api/playbacks",
        consumes = [SpringMediaType.APPLICATION_JSON_VALUE],
        produces = [SpringMediaType.APPLICATION_JSON_VALUE],
    )
    @ResponseStatus(HttpStatus.CREATED)
    fun createPlayback(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @Valid
        @RequestBody
        request: CreatePlaybackRequest,
    ): PlaybackLink {
        val ticket = playback.create(principal.userId, request.copyId, request.intent)
        return PlaybackLink(URI.create("$STREAMS_PATH/${ticket.token}"), ticket.expiresAt)
    }

    @Hidden
    @RequestMapping(path = ["$STREAMS_PATH/{ticket}"], method = [RequestMethod.GET, RequestMethod.HEAD])
    fun stream(
        @PathVariable
        ticket: String,
    ): ResponseEntity<Void> {
        val target = playback.redeem(ticket)
        return ResponseEntity
            .status(HttpStatus.TEMPORARY_REDIRECT)
            .cacheControl(CacheControl.noStore())
            .header("Referrer-Policy", "no-referrer")
            .location(target)
            .build()
    }

    private companion object {
        const val STREAMS_PATH = "/api/playback/streams"
    }
}

// ===== PlaybackLink.kt =====
data class CreatePlaybackRequest(
    val copyId: UUID,
    val intent: PlaybackIntent = PlaybackIntent.PLAY,
)

// The path contains a bearer credential. Do not generate a toString containing it.
internal class PlaybackLink(
    val streamUrl: URI,
    val expiresAt: Instant,
)

// ===== PlaybackProperties.kt =====
@Validated
@ConfigurationProperties("app.playback")
class PlaybackProperties(
    @get:DurationMin(seconds = 1)
    val ticketLifetime: Duration,
    @get:Min(256)
    val maxTicketLength: Int,
    @get:NotEmpty
    val videoSuffixes: Set<String>,
) {
    init {
        require(videoSuffixes.all { it.startsWith(".") && it.length > 1 && it.none(Char::isWhitespace) }) {
            "app.playback.video-suffixes must contain dot-prefixed extensions"
        }
    }
}

// ===== PlaybackQueries.kt =====
data class PlaybackCopy(
    val movieId: UUID,
    val account: AuthorizedAccount,
    val provider: ServiceProvider,
    val sourceId: String,
    val reauthorizationRequired: Boolean,
)

@Repository
class PlaybackQueries(private val dsl: DSLContext) {
    fun findOwnedCopy(userId: UUID, copyId: UUID): PlaybackCopy? = dsl
        .select(
            ENTRY_IDENTIFICATION.MEDIA_ID,
            LINKED_ACCOUNT.ID,
            LINKED_ACCOUNT.AUTHORIZATION_GENERATION,
            LINKED_ACCOUNT.PROVIDER,
            LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED,
            INVENTORY_ENTRY.SOURCE_ID,
        ).from(identifiedCopies(userId))
        .where(INVENTORY_ENTRY.ID.eq(copyId))
        .fetchOne { row ->
            PlaybackCopy(
                requireNotNull(row[ENTRY_IDENTIFICATION.MEDIA_ID]),
                AuthorizedAccount(
                    OwnerId(userId),
                    LinkedAccountId(requireNotNull(row[LINKED_ACCOUNT.ID])),
                    requireNotNull(row[LINKED_ACCOUNT.AUTHORIZATION_GENERATION]),
                ),
                requireNotNull(row[LINKED_ACCOUNT.PROVIDER]),
                requireNotNull(row[INVENTORY_ENTRY.SOURCE_ID]),
                requireNotNull(row[LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED]),
            )
        }
}

// ===== PlaybackService.kt =====
private val playbackServiceLogger = KotlinLogging.logger("vault.medialibrary.PlaybackService")

enum class PlaybackIntent { PLAY, COPY }

fun interface PlaybackCheckin {
    fun record(userId: UUID, movieId: UUID)
}

@Service
internal class PlaybackService(
    private val checkin: PlaybackCheckin,
    private val copies: PlaybackQueries,
    private val tickets: PlaybackTickets,
    sources: List<PlaybackSource>,
) {
    private val byProvider = indexByProvider(sources) { it.provider }

    fun create(userId: UUID, copyId: UUID, intent: PlaybackIntent): PlaybackTicket {
        val copy = requirePlayable(userId, copyId)
        val source =
            byProvider[copy.provider] ?: throw PlaybackUnavailableException("This account does not support playback")
        val target = source.resolve(copy.account, copy.sourceId)
        // A sync, reconnect or revocation may have completed during provider I/O.
        if (requirePlayable(userId, copyId).account != copy.account) {
            throw PlaybackUnavailableException("The account changed. Select the copy again.")
        }
        val ticket = tickets.issue(copyId, copy.account, target)
        playbackServiceLogger.atInfo {
            message = "Playback link issued"
            payload = mapOf("copyId" to copyId)
        }
        if (intent == PlaybackIntent.PLAY) {
            checkin.record(userId, copy.movieId)
        }
        return ticket
    }

    private fun requirePlayable(userId: UUID, copyId: UUID): PlaybackCopy {
        val copy = copies.findOwnedCopy(userId, copyId) ?: throw PlaybackCopyNotFoundException()
        if (copy.reauthorizationRequired) {
            throw ConnectionReauthorizationRequiredException()
        }
        return copy
    }

    fun redeem(token: String): URI {
        val grant = tickets.validate(token)
        val current = copies.findOwnedCopy(grant.account.owner.value, grant.copyId)
        if (current == null || current.reauthorizationRequired || current.account != grant.account) {
            throw InvalidPlaybackTicketException()
        }
        return grant.target
    }
}

// ===== PlaybackSource.kt =====

/** Resolve one copy on demand. Providers own the protocol for obtaining a direct stream. */
interface PlaybackSource {
    val provider: ServiceProvider

    fun resolve(account: AuthorizedAccount, sourceId: String): URI
}

class PlaybackUnavailableException(message: String) : RuntimeException(message)

class PlaybackCopyNotFoundException : RuntimeException("This copy is no longer available")

// ===== PlaybackTickets.kt =====
private val streamContext = EncryptionContext("STREAM")

class InvalidPlaybackTicketException : RuntimeException("Playback link expired or invalid")

// These values contain bearer credentials. Keep them out of generated string representations.
class PlaybackTicket(
    val token: String,
    val expiresAt: Instant,
)

class StreamGrant(
    val copyId: UUID,
    val account: AuthorizedAccount,
    val target: URI,
    val expiresAt: Instant,
)

@Component
class PlaybackTickets(
    private val codec: EncryptedJson,
    private val settings: PlaybackProperties,
    private val clock: Clock,
) {
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun issue(copyId: UUID, account: AuthorizedAccount, target: URI): PlaybackTicket {
        if (target.scheme != "https" || target.host.isNullOrBlank() || target.userInfo != null) {
            throw PlaybackUnavailableException("Provider returned an invalid playback link")
        }
        val grant = StreamGrant(copyId, account, target, clock.instant().plus(settings.ticketLifetime))
        val token = encoder.encodeToString(codec.encrypt(grant, streamContext))
        if (token.length > settings.maxTicketLength) {
            throw PlaybackUnavailableException("Stream URL exceeds the supported ticket size")
        }
        return PlaybackTicket(token, grant.expiresAt)
    }

    fun validate(token: String): StreamGrant {
        if (token.isBlank() || token.length > settings.maxTicketLength) {
            throw InvalidPlaybackTicketException()
        }
        val bytes = try {
            decoder.decode(token)
        } catch (_: IllegalArgumentException) {
            throw InvalidPlaybackTicketException()
        }
        val grant = try {
            codec.decrypt<StreamGrant>(bytes, streamContext)
        } catch (_: UnreadablePayloadException) {
            throw InvalidPlaybackTicketException()
        }
        if (!grant.expiresAt.isAfter(clock.instant())) {
            throw InvalidPlaybackTicketException()
        }
        return grant
    }
}

// ===== ProviderAuthorizationHandler.kt =====

/** Provider-specific device authorization handler plugged into `/api/connection-authorizations`. */
interface ProviderAuthorizationHandler {
    val provider: ServiceProvider

    fun start(userId: UUID, target: AuthorizedAccount? = null): ConnectionAuthorization.Pending

    fun find(userId: UUID, attemptId: UUID): ConnectionAuthorization?

    fun complete(userId: UUID, attemptId: UUID): ConnectionAuthorization?

    fun cancel(userId: UUID, attemptId: UUID): Boolean
}

// ===== ProviderController.kt =====
private const val PROVIDERS_PATH = "/api/providers"
private const val SVG_MEDIA_TYPE = "image/svg+xml"
private val PROVIDERS_CACHE_CONTROL = CacheControl.noCache()
private val LOGO_CACHE_CONTROL = CacheControl
    .maxAge(
        Duration.ofDays(30),
    ).cachePublic()
    .staleWhileRevalidate(Duration.ofDays(1))
private val SVG_CONTENT_TYPE = SpringMediaType.parseMediaType(SVG_MEDIA_TYPE)

data class Provider(
    val id: ServiceProvider,
    val displayName: String,
    val logoUrl: URI,
    val capabilities: Set<ProviderCapability>,
    val accountCardinality: AccountCardinality = id.accountCardinality,
)

private fun ServiceProvider.describe(capabilities: Set<ProviderCapability>) = Provider(
    id = this,
    displayName = when (this) {
        ServiceProvider.real_debrid -> "Real-Debrid"
        ServiceProvider.simkl -> "Simkl"
    },
    logoUrl = URI.create("$PROVIDERS_PATH/$literal/logo"),
    capabilities = capabilities,
)

@RestController
@RequestMapping(PROVIDERS_PATH)
internal class ProviderController(private val services: ServiceCatalog) {
    @GetMapping(produces = [SpringMediaType.APPLICATION_JSON_VALUE])
    fun listProviders(): ResponseEntity<Items<Provider>> = ResponseEntity
        .ok()
        .cacheControl(PROVIDERS_CACHE_CONTROL)
        .body(
            Items(
                ServiceProvider.entries.mapNotNull { provider ->
                    services.capabilities(provider).takeIf { it.isNotEmpty() }?.let { provider.describe(it) }
                },
            ),
        )

    @GetMapping("/{provider}/logo", produces = [SVG_MEDIA_TYPE])
    fun logo(@PathVariable provider: ServiceProvider): ResponseEntity<Resource> {
        val resource = ClassPathResource("providers/${provider.literal}.svg")
        if (!resource.exists()) {
            return ResponseEntity.notFound().build()
        }
        return ResponseEntity
            .ok()
            .cacheControl(LOGO_CACHE_CONTROL)
            .contentType(SVG_CONTENT_TYPE)
            .body(resource)
    }
}

// ===== ProviderIndex.kt =====
fun <T> indexByProvider(adapters: List<T>, providerOf: (T) -> ServiceProvider): Map<ServiceProvider, T> {
    val indexed = linkedMapOf<ServiceProvider, T>()
    for (adapter in adapters) {
        val key = providerOf(adapter)
        check(indexed.put(key, adapter) == null) { "Duplicate capability adapter registered for provider $key" }
    }
    return indexed
}

// ===== RateLimitingConfiguration.kt =====
@Configuration(proxyBeanMethods = false)
internal class RateLimitingConfiguration {
    @Bean
    fun rateLimiterRegistry(meters: MeterRegistry): RateLimiterRegistry =
        RateLimiterRegistry.ofDefaults().also { registry ->
            TaggedRateLimiterMetrics.ofRateLimiterRegistry(registry).bindTo(meters)
        }
}

// ===== RateLimitingInterceptor.kt =====
class RateLimitingInterceptor(
    private val limiter: RateLimiter,
    private val onRateLimited: () -> RuntimeException,
) : ClientHttpRequestInterceptor {
    override fun intercept(
        request: HttpRequest,
        body: ByteArray,
        execution: ClientHttpRequestExecution,
    ): ClientHttpResponse {
        if (!limiter.acquirePermission()) {
            throw onRateLimited()
        }
        return execution.execute(request, body)
    }
}

// ===== RealDebridAccess.kt =====
private val realDebridAccessLogger = KotlinLogging.logger("vault.medialibrary.RealDebridAccess")

@Service
class RealDebridAccess(
    private val connections: LinkedAccountRepository,
    private val codec: EncryptedJson,
    private val oauth: RealDebridOAuthClient,
    private val clock: Clock,
) {
    fun <T> authorized(connection: LinkedAccount, operation: (String) -> T): T {
        if (connection.provider != ServiceProvider.real_debrid) {
            throw ConnectionNotFoundException()
        }
        if (connection.reauthorizationRequired) {
            throw ConnectionReauthorizationRequiredException()
        }
        val credentials = credentialsFor(connection)
        if (!credentials.expiresAt.isAfter(clock.instant())) {
            return withRefreshedToken(refresh(connection, credentials), operation)
        }
        return try {
            operation(credentials.tokens.accessToken)
        } catch (_: RealDebridAuthorizationException) {
            withRefreshedToken(refresh(connection, credentials), operation)
        }
    }

    private class RefreshedAccess(
        val account: LinkedAccount,
        val token: String,
    )

    private fun <T> withRefreshedToken(access: RefreshedAccess, operation: (String) -> T): T = try {
        operation(access.token)
    } catch (_: RealDebridAuthorizationException) {
        requireReauthorization(access.account)
    }

    private fun credentialsFor(account: LinkedAccount): RealDebridCredentials = try {
        codec.decrypt<RealDebridCredentials>(account.credentials, account.credentialContext())
    } catch (_: UnreadablePayloadException) {
        requireReauthorization(account)
    }

    private fun requireReauthorization(account: LinkedAccount): Nothing {
        connections.markReauthorizationRequired(account)
        throw ConnectionReauthorizationRequiredException()
    }

    private fun refresh(connection: LinkedAccount, old: RealDebridCredentials): RefreshedAccess =
        connections.refreshOrReuse(
            connection,
            unavailable = { current ->
                if (current == null) {
                    throw ConnectionNotFoundException()
                }
                throw ConnectionReauthorizationRequiredException()
            },
            reuse = { current ->
                val refreshed = credentialsFor(current)
                if (!refreshed.expiresAt.isAfter(clock.instant())) {
                    throw ConnectionBusyException()
                }
                RefreshedAccess(current, refreshed.tokens.accessToken)
            },
        ) { claim ->
            try {
                val tokens =
                    try {
                        oauth.refresh(old.client, old.tokens.refreshToken)
                    } catch (_: RealDebridAuthorizationException) {
                        connections.markReauthorizationRequired(claim, requireNotNull(claim.refreshLeaseId))
                        throw ConnectionReauthorizationRequiredException()
                    }
                val refreshed = RealDebridCredentials(old.client, tokens, clock.instant().plusSeconds(tokens.expiresIn))
                val encrypted = codec.encrypt(refreshed, claim.credentialContext())
                connections.saveRefreshed(claim, encrypted)
                realDebridAccessLogger.atInfo {
                    message = "Real-Debrid credentials refreshed"
                    payload = mapOf("connectionId" to connection.id)
                }
                RefreshedAccess(connection.copy(credentials = encrypted), tokens.accessToken)
            } catch (error: Exception) {
                realDebridAccessLogger.atWarn {
                    message = "Real-Debrid credential refresh failed"
                    payload = mapOf("connectionId" to connection.id, "failureType" to error.javaClass.simpleName)
                }
                throw error
            }
        }
}

private fun LinkedAccount.credentialContext() = credentialContext(userId, externalAccountId)

// ===== RealDebridApi.kt =====
interface RealDebridApi {
    @GetExchange("/torrents/info/{id}")
    fun torrentInfo(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @PathVariable
        id: String,
    ): JsonNode?

    @GetExchange("/user")
    fun user(@RequestHeader(HttpHeaders.AUTHORIZATION) authorization: String): RealDebridUser?

    @GetExchange("/torrents")
    fun torrents(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @RequestParam
        page: Int,
        @RequestParam
        limit: Int,
    ): ResponseEntity<List<RealDebridTorrent>>

    @PostExchange(url = "/unrestrict/link", contentType = SpringMediaType.APPLICATION_FORM_URLENCODED_VALUE)
    fun unrestrictLink(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @RequestBody
        form: MultiValueMap<String, String>,
    ): UnrestrictedLink?
}

// ===== RealDebridClient.kt =====
private const val REAL_DEBRID_CLIENT_HTTPS_SCHEME = "https"
private const val REAL_DEBRID_CLIENT_BEARER_TOKEN_TYPE = "Bearer"
private const val TOTAL_COUNT_HEADER = "X-Total-Count"
private const val HTTP_UNAVAILABLE_FOR_LEGAL_REASONS = 451
private const val HTTP_BANDWIDTH_LIMIT_EXCEEDED = 509

@Component
class RealDebridClient(
    private val validator: Validator,
    private val api: RealDebridApi,
) {
    fun user(accessToken: String): RealDebridUser =
        validator.checked(api.user("$REAL_DEBRID_CLIENT_BEARER_TOKEN_TYPE $accessToken"))

    fun torrentInfo(accessToken: String, id: String): JsonNode {
        val detail = authorizedResponse { api.torrentInfo("$REAL_DEBRID_CLIENT_BEARER_TOKEN_TYPE $accessToken", id) }
        if (!detail.isObject || !detail.path("id").isString || detail.path("id").asString() != id ||
            !detail.path("filename").isString || !detail.path("files").isArray ||
            detail.path("files").any {
                !it.isObject || !it.path("path").isString || !it.path("bytes").isIntegralNumber ||
                    it.path("bytes").asLong() < 0
            }
        ) {
            throw RealDebridException("Invalid Real-Debrid source details")
        }
        val original = detail.path("original_filename")
        if (!original.isMissingNode && !original.isNull && !original.isString) {
            throw RealDebridException("Invalid Real-Debrid original filename")
        }
        return detail
    }

    fun torrentPlayback(accessToken: String, id: String): TorrentPlayback {
        val detail = torrentInfo(accessToken, id)
        val linksNode = detail.path("links")
        if (!linksNode.isArray || linksNode.any { !it.isString || it.asString().isBlank() }) {
            throw RealDebridException("Invalid Real-Debrid torrent links")
        }
        val files =
            buildList {
                for (node in detail.path("files")) {
                    val fileId = node.path("id")
                    val selected = node.path("selected")
                    if (!fileId.isIntegralNumber || fileId.asInt() <= 0 ||
                        !selected.isIntegralNumber || selected.asInt() !in 0..1
                    ) {
                        throw RealDebridException("Invalid Real-Debrid file metadata")
                    }
                    add(
                        TorrentFile(
                            path = node.path("path").asString(),
                            bytes = node.path("bytes").asLong(),
                            selected = selected.asInt() == 1,
                        ),
                    )
                }
            }
        val links = buildList {
            for (node in linksNode) {
                add(node.asString())
            }
        }
        return TorrentPlayback(files = files, links = links)
    }

    fun unrestrictLink(accessToken: String, link: String): UnrestrictedLink {
        val form = LinkedMultiValueMap<String, String>().apply { add("link", link) }
        val unrestricted = validator.checked(
            authorizedResponse { api.unrestrictLink("$REAL_DEBRID_CLIENT_BEARER_TOKEN_TYPE $accessToken", form) },
        )
        val parsed =
            try {
                URI.create(unrestricted.download)
            } catch (_: IllegalArgumentException) {
                throw RealDebridException("Invalid Real-Debrid download URL")
            }
        if (parsed.scheme != REAL_DEBRID_CLIENT_HTTPS_SCHEME || parsed.host.isNullOrBlank() ||
            parsed.userInfo != null
        ) {
            throw RealDebridException("Invalid Real-Debrid download URL")
        }
        return unrestricted
    }

    private fun <T : Any> authorizedResponse(operation: () -> T?): T = try {
        operation() ?: throw RealDebridException("Missing Real-Debrid response", retryable = true)
    } catch (_: HttpClientErrorException.Unauthorized) {
        throw RealDebridAuthorizationException()
    } catch (ex: RestClientResponseException) {
        when (ex.statusCode.value()) {
            HTTP_UNAVAILABLE_FOR_LEGAL_REASONS -> throw RealDebridException(
                "Real-Debrid refused this request (451); the release may be blocked or the account temporarily paused",
            )

            HTTP_BANDWIDTH_LIMIT_EXCEEDED -> throw RealDebridException(
                "Real-Debrid account slots or bandwidth limit exceeded",
            )

            else -> throw ex
        }
    }

    fun torrents(accessToken: String, page: Int, limit: Int): TorrentPage {
        val response =
            authorizedResponse { api.torrents("$REAL_DEBRID_CLIENT_BEARER_TOKEN_TYPE $accessToken", page, limit) }
        val entries =
            if (response.statusCode == HttpStatus.NO_CONTENT) {
                emptyList()
            } else {
                response.body ?: throw RealDebridException("Missing Real-Debrid torrent response", retryable = true)
            }
        if (entries.size > limit) {
            throw RealDebridException("Real-Debrid exceeded the requested page size")
        }
        val ids = mutableSetOf<String>()
        for (entry in entries) {
            validator.checked(entry)
            if (!ids.add(entry.id)) {
                throw RealDebridException("Real-Debrid repeated an entry within a page", retryable = true)
            }
        }
        return TorrentPage(entries, totalCount(response.headers))
    }

    // Missing means unknown; a present but invalid count is a provider fault.
    private fun totalCount(headers: HttpHeaders): Long? {
        val raw = headers.getFirst(TOTAL_COUNT_HEADER) ?: return null
        val count = raw.toLongOrNull()
        if (count == null || count < 0) {
            throw RealDebridException("Invalid Real-Debrid total count")
        }
        return count
    }
}

// ===== RealDebridCredentials.kt =====
// Persisted JSON field names are stable; Kotlin package names are not stored.
class RealDebridCredentials(
    val client: DeviceCredentials,
    val tokens: RealDebridTokens,
    val expiresAt: Instant,
)

fun credentialContext(userId: UUID, externalAccountId: String) =
    EncryptionContext("real-debrid:account:$userId:$externalAccountId")

// ===== RealDebridException.kt =====
open class RealDebridException(
    message: String,
    retryable: Boolean = false,
) : UpstreamServiceException(message, retryable)

class RealDebridAuthorizationException : RealDebridException("Real-Debrid rejected authorization")

// ===== RealDebridHttpConfiguration.kt =====
@Configuration(proxyBeanMethods = false)
@ImportHttpServices(group = "realdebrid", types = [RealDebridApi::class])
class RealDebridHttpConfiguration {
    @Bean
    fun realDebridHttpGroup(pacing: RealDebridRequestPacing): RestClientHttpServiceGroupConfigurer =
        RestClientHttpServiceGroupConfigurer { groups ->
            groups.filterByName("realdebrid").forEachClient { _, builder -> builder.requestInterceptor(pacing) }
        }
}

// ===== RealDebridInventorySource.kt =====
private val realDebridInventorySourceLogger = KotlinLogging.logger("vault.medialibrary.RealDebridInventorySource")

@Component
internal class RealDebridInventorySource(
    private val access: RealDebridAccess,
    private val client: RealDebridClient,
) : ProviderInventorySource {
    override val provider: ServiceProvider = ServiceProvider.real_debrid

    override fun listPage(connection: LinkedAccount, page: Int, limit: Int): InventoryPage {
        require(page > 0)
        require(limit in 1..MAX_TORRENT_PAGE_SIZE)
        val result = access.authorized(connection) { token -> client.torrents(token, page, limit) }
        realDebridInventorySourceLogger.atInfo {
            message = "Real-Debrid torrent page read"
            payload = mapOf("connectionId" to connection.id, "page" to page, "entryCount" to result.entries.size)
        }
        return InventoryPage(
            entries = result.entries.map { torrent ->
                InventoryItem(
                    sourceId = torrent.id,
                    name = torrent.filename,
                    infoHash = torrent.hash,
                    sizeBytes = torrent.bytes,
                    available = torrent.downloaded,
                    addedAt = torrent.added,
                    completedAt = torrent.ended,
                )
            },
            totalCount = result.totalCount,
        )
    }
}

// ===== RealDebridModels.kt =====
// Secret-bearing wire objects deliberately do not generate toString().
class DeviceCode(
    @param:JsonProperty("device_code")
    @get:NotBlank
    val deviceCode: String,
    @param:JsonProperty("user_code")
    @get:NotBlank
    val userCode: String,
    @param:JsonProperty("verification_url")
    val verificationUrl: URI,
    @param:JsonProperty("expires_in")
    @get:Positive
    @get:Max(3600)
    val expiresIn: Long,
    @get:Positive
    @get:Max(60)
    val interval: Int,
)

class DeviceCredentials(
    @param:JsonProperty("client_id")
    @get:NotBlank
    val clientId: String,
    @param:JsonProperty("client_secret")
    @get:NotBlank
    val clientSecret: String,
)

class RealDebridTokens(
    @param:JsonProperty("access_token")
    @get:NotBlank
    val accessToken: String,
    @param:JsonProperty("refresh_token")
    @get:NotBlank
    val refreshToken: String,
    @param:JsonProperty("expires_in")
    @get:Positive
    val expiresIn: Long,
    @param:JsonProperty("token_type")
    val tokenType: String,
)

class RealDebridUser(
    @get:Positive
    val id: Long,
    @get:NotBlank
    val username: String,
    @get:NotBlank
    val email: String,
)

class UnrestrictedLink(
    @get:NotBlank
    val download: String,
    @get:NotBlank
    val filename: String,
)

internal fun <T : Any> Validator.checked(value: T?): T {
    if (value == null || validate(value).isNotEmpty()) {
        throw RealDebridException("Invalid Real-Debrid response")
    }
    return value
}

// ===== RealDebridOAuthClient.kt =====
private const val REAL_DEBRID_O_AUTH_CLIENT_HTTPS_SCHEME = "https"
private const val PARAM_CLIENT_ID = "client_id"
private const val DEVICE_GRANT_TYPE = "http://oauth.net/grant_type/device/1.0"
private const val REAL_DEBRID_O_AUTH_CLIENT_BEARER_TOKEN_TYPE = "Bearer"
private val ALLOWED_VERIFICATION_HOSTS = setOf("real-debrid.com", "www.real-debrid.com")
private val AUTH_REJECTED_STATUSES = setOf(400, 401, 403)

@Component
class RealDebridOAuthClient(
    settings: RealDebridProperties,
    builder: RestClient.Builder,
    private val validator: Validator,
    pacing: RealDebridRequestPacing,
) {
    private val oauth =
        builder
            .clone()
            .baseUrl(settings.oauthUrl.toString())
            .requestInterceptor(pacing)
            .build()
    private val clientId = settings.clientId

    fun start(): DeviceCode {
        val device =
            validator.checked(
                oauth
                    .get()
                    .uri {
                        it
                            .path("device/code")
                            .queryParam(PARAM_CLIENT_ID, clientId)
                            .queryParam("new_credentials", "yes")
                            .build()
                    }.retrieve()
                    .body<DeviceCode>(),
            )
        if (device.verificationUrl.scheme != REAL_DEBRID_O_AUTH_CLIENT_HTTPS_SCHEME ||
            device.verificationUrl.host !in ALLOWED_VERIFICATION_HOSTS
        ) {
            throw RealDebridException("Invalid Real-Debrid verification URL")
        }
        return device
    }

    fun credentials(code: String): DeviceCredentials? = oauth
        .get()
        .uri {
            it
                .path("device/credentials")
                .queryParam(PARAM_CLIENT_ID, clientId)
                .queryParam("code", code)
                .build()
        }.exchange { _, response ->
            // Real-Debrid returns 403 while device approval is pending.
            if (response.statusCode.value() == HttpStatus.FORBIDDEN.value()) {
                null
            } else if (response.statusCode == HttpStatus.TOO_MANY_REQUESTS || response.statusCode.is5xxServerError) {
                throw response.createException()
            } else if (!response.statusCode.is2xxSuccessful) {
                throw RealDebridException("Real-Debrid authorization failed; start again")
            } else {
                validator.checked(response.bodyTo(DeviceCredentials::class.java))
            }
        }

    fun authorize(credentials: DeviceCredentials, deviceCode: String): RealDebridTokens =
        exchangeToken(credentials, deviceCode)

    // Real-Debrid refresh uses its device grant with the refresh token in `code`.
    fun refresh(credentials: DeviceCredentials, refreshToken: String): RealDebridTokens =
        exchangeToken(credentials, refreshToken)

    private fun exchangeToken(credentials: DeviceCredentials, code: String): RealDebridTokens {
        val form =
            LinkedMultiValueMap<String, String>().apply {
                add(PARAM_CLIENT_ID, credentials.clientId)
                add("client_secret", credentials.clientSecret)
                add("code", code)
                add("grant_type", DEVICE_GRANT_TYPE)
            }
        return validator
            .checked(
                oauth
                    .post()
                    .uri("token")
                    .contentType(APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .onStatus({ it.value() in AUTH_REJECTED_STATUSES }) { _, _ ->
                        throw RealDebridAuthorizationException()
                    }.body<RealDebridTokens>(),
            ).also {
                if (!it.tokenType.equals(REAL_DEBRID_O_AUTH_CLIENT_BEARER_TOKEN_TYPE, ignoreCase = true)) {
                    throw RealDebridException("Unsupported Real-Debrid token type")
                }
            }
    }
}

// ===== RealDebridPlaybackSource.kt =====
@Component
internal class RealDebridPlaybackSource(
    private val connections: LinkedAccountRepository,
    private val access: RealDebridAccess,
    private val client: RealDebridClient,
    private val videos: VideoSelection,
) : PlaybackSource {
    override val provider = ServiceProvider.real_debrid

    override fun resolve(account: AuthorizedAccount, sourceId: String): URI {
        val torrent = access.authorized(resolveConnection(connections, account)) { token ->
            client.torrentPlayback(token, sourceId)
        }
        val selected = torrent.files.filter { it.selected }
        if (selected.size != torrent.links.size) {
            throw PlaybackUnavailableException("Real-Debrid did not provide a link for each selected file")
        }
        val index = videos.largestIndex(selected, TorrentFile::path, TorrentFile::bytes)
        val file = selected[index]
        val link = torrent.links[index]
        // Reload the same grant, including any refreshed credentials, before unrestricting the link.
        val stream = access.authorized(resolveConnection(connections, account)) { token ->
            client.unrestrictLink(token, link)
        }
        if (selected.size > 1 && file.path.substringAfterLast('/') != stream.filename) {
            throw PlaybackUnavailableException("Provider returned a link for a different file")
        }
        return URI.create(stream.download)
    }
}

// ===== RealDebridProperties.kt =====
@ConfigurationProperties("app.real-debrid")
class RealDebridProperties(
    val clientId: String,
    val oauthUrl: URI,
    val requestInterval: Duration,
    val requestWaitTimeout: Duration,
) {
    init {
        require(clientId.isNotBlank()) { "app.real-debrid.client-id must be nonblank" }
        requireHttpBaseUri(oauthUrl, "app.real-debrid.oauth-url")
        require(requestInterval >= Duration.ofMillis(1)) { "app.real-debrid.request-interval must be at least 1ms" }
        require(requestWaitTimeout >= requestInterval) {
            "app.real-debrid.request-wait-timeout must be at least request-interval"
        }
    }
}

// ===== RealDebridRequestPacing.kt =====

/** Outbound Real-Debrid rate limiter backed by Resilience4j and exported to Micrometer. */
@Component
class RealDebridRequestPacing(
    settings: RealDebridProperties,
    registry: RateLimiterRegistry,
) : ClientHttpRequestInterceptor by RateLimitingInterceptor(
    limiter = registry.rateLimiter(
        "real-debrid",
        RateLimiterConfig
            .custom()
            .limitForPeriod(1)
            .limitRefreshPeriod(settings.requestInterval)
            .timeoutDuration(settings.requestWaitTimeout)
            .build(),
    ),
    onRateLimited = { RealDebridException("Real-Debrid request budget is busy", retryable = true) },
)

// ===== RealDebridSourceDetailsReader.kt =====
@Component
internal class RealDebridSourceDetailsReader(
    private val access: RealDebridAccess,
    private val client: RealDebridClient,
) : ProviderSourceDetailsReader {
    override val provider: ServiceProvider = ServiceProvider.real_debrid

    override fun readDetails(connection: LinkedAccount, sourceId: String): SourceEvidence {
        val detail = access.authorized(connection) { token -> client.torrentInfo(token, sourceId) }
        return SourceEvidence(
            filename = detail.path("filename").asString(),
            originalFilename = detail.path("original_filename").takeIf { it.isString }?.asString(),
            files = detail.path("files").values().map { file ->
                SourceEvidence.File(file.path("path").asString(), file.path("bytes").asLong())
            },
        )
    }
}

// ===== RealDebridTorrent.kt =====
const val MAX_TORRENT_PAGE_SIZE = 5000

// Preserve provider values. Download links and other private wire fields are not exposed.
class RealDebridTorrent(
    @get:NotBlank
    val id: String,
    @get:NotBlank
    val filename: String,
    @get:NotBlank
    val hash: String,
    @get:PositiveOrZero
    val bytes: Long,
    @get:NotBlank
    val host: String,
    @get:Min(0)
    @get:Max(100)
    val progress: Int,
    @get:NotBlank
    val status: String,
    val added: Instant,
    val ended: Instant? = null,
) {
    val downloaded: Boolean get() = status == "downloaded"
}

class TorrentPage(
    val entries: List<RealDebridTorrent>,
    val totalCount: Long?,
)

class TorrentFile(
    val path: String,
    val bytes: Long,
    val selected: Boolean,
)

class TorrentPlayback(
    val files: List<TorrentFile>,
    val links: List<String>,
)

// ===== ReleaseOnFailure.kt =====

/** Release a claimed lease on failure. Keep any cleanup exception attached to the original error. */
inline fun <T> releaseOnFailure(release: () -> Unit, block: () -> T): T = try {
    block()
} catch (error: Exception) {
    try {
        release()
    } catch (cleanup: Exception) {
        if (cleanup !== error) {
            error.addSuppressed(cleanup)
        }
    }
    throw error
}

// ===== RequestDiagnosticsFilter.kt =====
private const val REQUEST_ID_ATTRIBUTE = "vault.requestId"

/** Use the server span for support diagnostics. Never echo an inbound request ID. */
internal class RequestDiagnosticsFilter(private val commit: String) : OncePerRequestFilter() {
    override fun shouldNotFilterAsyncDispatch(): Boolean = false

    override fun shouldNotFilterErrorDispatch(): Boolean = false

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val id = request.getAttribute(REQUEST_ID_ATTRIBUTE) as? String
            ?: MDC.get("spanId")
            ?: UUID.randomUUID().leastSignificantBits.toHexString()
        request.setAttribute(REQUEST_ID_ATTRIBUTE, id)
        response.setHeader("X-Request-ID", id)
        response.setHeader("X-Vault-Build", commit)
        withLoggingContext("requestId" to id) {
            filterChain.doFilter(request, response)
        }
    }
}

// ===== RetryAfterHeader.kt =====

/** Parses an HTTP Retry-After header value (seconds or RFC 1123 HTTP-date) relative to [clock]. */
fun parseRetryAfterOrNull(value: String, clock: Clock): Duration? {
    val header = value.trim()
    if (header.all { it in '0'..'9' }) {
        return header.toLongOrNull()?.let(Duration::ofSeconds)
    }
    return try {
        Duration
            .between(clock.instant(), ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant())
            .coerceAtLeast(Duration.ZERO)
    } catch (_: DateTimeParseException) {
        null
    }
}

/** HTTP delays use whole seconds. Truncation would allow a request before the deadline. */
fun Duration.toSecondsCeiling(): Long = if (nano == 0) {
    seconds
} else {
    seconds + 1
}

// ===== ScanContracts.kt =====
// Temporal's standard converter needs explicit creators, independently of Boot's HTTP mapper.
data class ScanRequest
@JsonCreator
constructor(
    @param:JsonProperty("userId")
    val userId: UUID,
    @param:JsonProperty("connectionId")
    val connectionId: UUID,
    @param:JsonProperty("authorizationGeneration")
    val authorizationGeneration: UUID,
    @param:JsonProperty("policy")
    val policy: ScanPolicy,
) {
    @get:JsonIgnore
    val connection: AuthorizedAccount
        get() = AuthorizedAccount(OwnerId(userId), LinkedAccountId(connectionId), authorizationGeneration)
}

@Validated
@ConfigurationProperties("app.inventory.scan")
data class ScanPolicy
@JsonCreator
constructor(
    @param:JsonProperty("pageSize")
    @get:Min(1)
    @get:Max(100)
    val pageSize: Int,
    @param:JsonProperty("attemptTimeout")
    @get:DurationMin(seconds = 30)
    val attemptTimeout: Duration,
    @param:JsonProperty("totalTimeout")
    @get:DurationMin(seconds = 30)
    val totalTimeout: Duration,
    @param:JsonProperty("heartbeatTimeout")
    @get:DurationMin(seconds = 1)
    val heartbeatTimeout: Duration,
    @param:JsonProperty("maxAttempts")
    @get:Min(1)
    val maxAttempts: Int,
    @param:JsonProperty("cleanupTimeout")
    @get:DurationMin(seconds = 45)
    val cleanupTimeout: Duration,
) {
    init {
        require(pageSize in 1..100)
        require(attemptTimeout >= Duration.ofSeconds(30) && totalTimeout >= attemptTimeout)
        require(heartbeatTimeout >= Duration.ofSeconds(1) && heartbeatTimeout < attemptTimeout)
        require(maxAttempts > 0)
        require(cleanupTimeout >= Duration.ofSeconds(45))
    }
}

data class ScanScope
@JsonCreator
constructor(
    @param:JsonProperty("request")
    val request: ScanRequest,
    @param:JsonProperty("epoch")
    val epoch: Long,
) {
    init {
        require(epoch > 0) { "ScanScope epoch must be positive" }
    }
}

sealed interface ScanStart {
    data class Published(val removed: Long) : ScanStart
}

data class ScanAttempt(
    val scope: ScanScope,
    val id: UUID,
    val number: Int,
) : ScanStart {
    init {
        require(number > 0) { "ScanAttempt number must be positive" }
    }
}

class StaleInventoryScanException : RuntimeException("Inventory scan no longer has write permission")

class UnstableInventoryException :
    RuntimeException("Provider inventory changed or repeated entries; retry the full scan")

// ===== ScanProgress.kt =====

/** Pagination covers every provider row, even when an unfinished copy is ineligible for publication. */
internal class ScanProgress(private val pageSize: Int) {
    private var expected: Long? = null
    private val seen = mutableSetOf<String>()
    val observed: Int get() = seen.size
    val skipped: Int get() = observed - downloaded
    var downloaded = 0
        private set
    var nextPage = 1
        private set
    var complete = false
        private set

    fun accept(page: InventoryPage): List<InventoryItem> {
        check(!complete)
        val total = page.totalCount ?: expected
        if (page.entries.size > pageSize || (expected != null && total != expected)) {
            throw UnstableInventoryException()
        }
        expected = total
        val available = mutableListOf<InventoryItem>()
        for (item in page.entries) {
            if (!seen.add(item.sourceId)) {
                throw UnstableInventoryException()
            }
            if (item.available) {
                available.add(item)
            }
        }
        val shortPage = page.entries.size < pageSize
        if (total != null && (observed > total || (shortPage && observed.toLong() != total))) {
            throw UnstableInventoryException()
        }
        downloaded += available.size
        complete = shortPage || observed.toLong() == total
        if (!complete) {
            nextPage = Math.incrementExact(nextPage)
        }
        return available
    }
}

// ===== SecurityConfiguration.kt =====
@Configuration(proxyBeanMethods = false)
internal class SecurityConfiguration {
    @Bean
    fun securityFilterChain(
        http: HttpSecurity,
        oidcUsers: AppOidcUserService,
        settings: IdentityProperties,
    ): SecurityFilterChain {
        http {
            authorizeHttpRequests {
                authorize("/error", permitAll)
                authorize("/actuator/health", permitAll)
                authorize("/api/auth/csrf", permitAll)
                authorize("/api/playback/streams/*", permitAll)
                authorize(anyRequest, authenticated)
            }
            // The web app is served from the same origin; it owns "/" and starts sign-in at
            // /oauth2/authorization/google. The callback is /login/oauth2/code/google.
            oauth2Login {
                loginPage = settings.loginPage
                defaultSuccessUrl(settings.loginSuccessUrl, true)
                failureUrl = settings.loginFailureUrl
                userInfoEndpoint {
                    oidcUserService = oidcUsers
                }
            }
            exceptionHandling {
                authenticationEntryPoint = HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)
                accessDeniedHandler = AccessDeniedHandler { _, response, error ->
                    if (error is CsrfException) {
                        response.setHeader("X-Vault-Csrf-Invalid", "1")
                    }
                    response.status = HttpStatus.FORBIDDEN.value()
                }
            }
            requestCache { requestCache = NullRequestCache() }
            logout { logoutSuccessHandler = HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT) }
        }
        return http.build()
    }
}

// ===== ServiceCatalog.kt =====
enum class ProviderCapability {
    INVENTORY,
    PLAYBACK,
    WATCHLIST,
}

enum class AccountCardinality { SINGLE, MULTIPLE }

val ServiceProvider.accountCardinality: AccountCardinality
    get() = when (this) {
        ServiceProvider.simkl -> AccountCardinality.SINGLE
        ServiceProvider.real_debrid -> AccountCardinality.MULTIPLE
    }

interface ServiceCatalog {
    val inventoryServices: Set<ServiceProvider>
    fun capabilities(provider: ServiceProvider): Set<ProviderCapability>

    fun offers(capability: ProviderCapability): Boolean = ServiceProvider.entries.any { capability in capabilities(it) }
}

// ===== ServiceProviderSchemaVerifier.kt =====

/** Fails startup immediately if the PostgreSQL service_provider enum drifts from the Kotlin enum. */
@Component
@ConditionalOnProperty(name = ["app.schema-verification.enabled"], matchIfMissing = true)
class ServiceProviderSchemaVerifier(private val dsl: DSLContext) : SmartInitializingSingleton {
    override fun afterSingletonsInstantiated() {
        verify()
    }

    fun verify() {
        val dbValues =
            dsl
                .fetch(
                    """
                    SELECT e.enumlabel
                    FROM pg_enum e
                    JOIN pg_type t ON t.oid = e.enumtypid
                    JOIN pg_namespace n ON n.oid = t.typnamespace
                    WHERE t.typname = 'service_provider'
                      AND n.nspname = current_schema()
                    """.trimIndent(),
                ).getValues(0, String::class.java)
                .toSet()
        val kotlinValues = ServiceProvider.entries.map { it.literal }.toSet()
        check(dbValues == kotlinValues) {
            "Database service_provider enum $dbValues does not match Kotlin ServiceProvider $kotlinValues"
        }
    }
}

// ===== SimklAccountAccess.kt =====
interface SimklAccountAccess {
    fun getValidConnection(userId: UUID, rejected: ActiveSimklConnection? = null): ActiveSimklConnection?
    fun markReauthorizationRequired(userId: UUID, active: ActiveSimklConnection)
}

class ActiveSimklConnection(
    val connectionId: UUID,
    val authorizationGeneration: UUID,
    val credentials: SimklCredentials,
    val displayName: String?,
    val canWrite: Boolean = false,
)

// ===== SimklAccountApis.kt =====

/** Authenticated Simkl user endpoints (`simkl-authed` HTTP service group). */
internal interface SimklUsersApi {
    @GetExchange("/users/settings")
    fun settings(@RequestHeader(HttpHeaders.AUTHORIZATION) authorization: String): SimklUserSettingsDto?
}

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class SimklUserSettingsDto(
    val account: AccountDto,
    val user: UserDto,
) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    data class AccountDto(val id: String)

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class UserDto(val name: String? = null)
}

// ===== SimklAccountClient.kt =====
@Service
class SimklAccountClient internal constructor(
    private val usersApi: SimklUsersApi,
    private val clock: Clock,
) {
    /** Fetches the authenticated Simkl user's canonical account ID and display name. */
    fun fetchUserProfile(accessToken: String): SimklUserProfile {
        val dto =
            simklRequest(clock) { usersApi.settings("Bearer $accessToken") }
                ?: throw SimklUpstreamException("Empty response from Simkl /users/settings")
        val accountId =
            dto.account.id.takeIf { it.isNotBlank() }
                ?: throw SimklUpstreamException("Simkl /users/settings did not include account.id")
        return SimklUserProfile(
            accountId = accountId,
            displayName = dto.user.name?.takeIf { it.isNotBlank() },
        )
    }
}

// ===== SimklAuthorizationModels.kt =====
class SimklTokenResponse(
    val accessToken: String,
    val refreshToken: String,
    val expiresInSeconds: Long,
    val scope: String,
)

class SimklDeviceCodeResponse(
    val deviceCode: String,
    val userCode: String,
    val verificationUriComplete: String,
    val expiresInSeconds: Long,
    val intervalSeconds: Int,
)

sealed interface SimklDevicePollResult {
    class Approved(val tokens: SimklTokenResponse) : SimklDevicePollResult

    data object Pending : SimklDevicePollResult

    data object SlowDown : SimklDevicePollResult

    data object Expired : SimklDevicePollResult

    data object Denied : SimklDevicePollResult
}

// ===== SimklCatalogApis.kt =====

/**
 * Unauthenticated, Cloudflare edge-cached Simkl catalog endpoints (`simkl-public` HTTP service group).
 * Kept in a separate interface and HTTP group so `Authorization` is never sent here by construction.
 */
internal interface SimklCatalogApi {
    @GetExchange("/movies/{id}")
    fun movie(@PathVariable id: Long): SimklMovieDetailDto?
}

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class SimklMovieDetailDto(
    val ids: SimklIdsDto,
    val title: String? = null,
    val year: Int? = null,
    val fanart: String? = null,
    val logo: String? = null,
    val poster: String? = null,
    val released: String? = null,
    val runtime: Int? = null,
    val overview: String? = null,
    @param:JsonProperty("original_language")
    val originalLanguage: String? = null,
    val country: String? = null,
    val certification: String? = null,
    val trailers: List<TrailerDto>? = null,
    val genres: List<String>? = null,
    val director: String? = null,
    @param:JsonProperty("users_recommendations")
    val usersRecommendations: List<RecommendationDto>? = null,
    val similar: List<RecommendationDto>? = null,
) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    data class TrailerDto(
        val youtube: String? = null,
        val type: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class RecommendationDto(
        val title: String? = null,
        val year: Int? = null,
        val fanart: String? = null,
        val logo: String? = null,
        val ids: SimklIdsDto? = null,
    )
}

// ===== SimklCatalogClient.kt =====
@Service
class SimklCatalogClient internal constructor(
    private val catalogApi: SimklCatalogApi,
    private val clock: Clock,
) {
    fun fetchMovieDetail(simklId: Long): SimklMovieDetail? {
        val dto = try {
            simklRequest(clock) { catalogApi.movie(simklId) }
        } catch (_: HttpClientErrorException.NotFound) {
            return null
        } ?: return null
        if (dto.ids.simkl != simklId) {
            throw SimklUpstreamException("Mismatched Simkl movie details")
        }
        val bestTrailer = dto.trailers
            .orEmpty()
            .filterNot { it.youtube.isNullOrBlank() }
            .minByOrNull {
                when (it.type?.lowercase()) {
                    "trailer" -> 0
                    "teaser" -> 1
                    else -> 2
                }
            }?.youtube
        return SimklMovieDetail(
            simklId = simklId,
            title = dto.title,
            year = dto.year,
            recommendations = mapRelatedMovies(dto.usersRecommendations),
            similar = mapRelatedMovies(dto.similar),
            slug = dto.ids.slug?.takeIf { it.isNotBlank() },
            imdbId = dto.ids.imdb?.takeIf { it.isNotBlank() },
            fanartPath = artworkPath(dto.fanart),
            logoPath = artworkPath(dto.logo),
            posterPath = artworkPath(dto.poster),
            releasedDate = parseLocalDateOrNull(dto.released),
            youtubeTrailerKey = bestTrailer,
            runtimeMinutes = dto.runtime?.takeIf { it > 0 },
            genres = dto.genres.orEmpty().filter { it.isNotBlank() },
            director = dto.director?.takeIf { it.isNotBlank() },
            overview = dto.overview?.takeIf { it.isNotBlank() },
            originalLanguage = dto.originalLanguage?.takeIf { it.isNotBlank() },
            country = dto.country?.takeIf { it.isNotBlank() },
            certification = dto.certification?.takeIf { it.isNotBlank() },
            tmdbId = parseTmdbIdOrNull(dto.ids.tmdb),
        )
    }

    private fun mapRelatedMovies(items: List<SimklMovieDetailDto.RecommendationDto>?): List<SimklRecommendedMovie> =
        items.orEmpty().mapNotNull { rec ->
            val recId = rec.ids?.simkl?.takeIf { it > 0L } ?: return@mapNotNull null
            val recTitle = rec.title?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SimklRecommendedMovie(
                simklId = recId,
                slug = rec.ids.slug?.takeIf { it.isNotBlank() },
                title = recTitle,
                year = rec.year,
                fanartPath = artworkPath(rec.fanart),
                logoPath = artworkPath(rec.logo),
            )
        }

    private fun parseLocalDateOrNull(raw: String?): LocalDate? = raw
        ?.trim()
        ?.take(10)
        ?.takeIf { it.length == 10 }
        ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
}

// ===== SimklConnectionService.kt =====
private val simklConnectionServiceLogger = KotlinLogging.logger("vault.medialibrary.SimklConnectionService")

/** Plain class (not `data class`) so encrypted/decrypted tokens never leak in `toString()`. */
@JsonIgnoreProperties(ignoreUnknown = true)
class SimklStoredToken(
    val accessToken: String,
    val refreshToken: String,
    val scope: String,
    val expiresAt: Instant? = null,
    val displayName: String? = null,
)

/**
 * Manages per-user Tink-encrypted Simkl AUTH V2 connections via Vault's shared `linked_account` table
 * (`ServiceProvider.simkl`) and Postgres refresh leases (`claimRefresh` / `saveRefreshed`).
 * Implements [ProviderConnectionRevoker] so `DELETE /api/connections/{id}` revokes Simkl grants cleanly.
 */
@Service
class SimklConnectionService(
    private val connections: LinkedAccountRepository,
    private val codec: EncryptedJson,
    private val oauth: SimklOAuthClient,
    private val settings: WatchlistProperties,
    private val clock: Clock,
) : ProviderConnectionRevoker,
    SimklAccountAccess {
    override val provider: ServiceProvider = ServiceProvider.simkl

    fun saveConnection(userId: UUID, profile: SimklUserProfile, tokens: SimklTokenResponse): UUID {
        val now = clock.instant()
        val encrypted =
            codec.encrypt(
                SimklStoredToken(
                    accessToken = tokens.accessToken,
                    refreshToken = tokens.refreshToken,
                    scope = tokens.scope,
                    expiresAt = now.plusSeconds(tokens.expiresInSeconds),
                    displayName = profile.displayName,
                ),
                credentialContext(userId, profile.accountId),
            )
        return connections.linkAccount(
            provider = ServiceProvider.simkl,
            userId = userId,
            externalAccountId = profile.accountId,
            credentials = encrypted,
        )
    }

    override fun getValidConnection(userId: UUID, rejected: ActiveSimklConnection?): ActiveSimklConnection? {
        if (!oauth.isConfigured()) {
            throw ProviderNotConfiguredException()
        }
        val row = connections.findSingleAccount(userId, ServiceProvider.simkl) ?: return null
        if (row.reauthorizationRequired) {
            return null
        }
        if (rejected != null && !rejected.matches(row)) {
            return null
        }
        val stored = decode(userId, row) ?: return null
        val refreshThreshold = clock.instant().plus(settings.tokenRefreshLeeway)
        val isFresh = stored.expiresAt != null && stored.expiresAt.isAfter(refreshThreshold)
        if (isFresh && stored.accessToken != rejected?.credentials?.accessToken) {
            return toActive(row, stored)
        }
        return refreshWithLease(userId, row, stored)
    }

    private fun ActiveSimklConnection.matches(row: LinkedAccount) =
        connectionId == row.id && authorizationGeneration == row.authorizationGeneration

    override fun markReauthorizationRequired(userId: UUID, active: ActiveSimklConnection) {
        val row = connections.findOwned(userId, active.connectionId) ?: return
        if (!active.matches(row) || decode(userId, row)?.accessToken != active.credentials.accessToken) {
            return
        }
        connections.markReauthorizationRequired(row)
    }

    override fun revoke(account: LinkedAccount) {
        if (!oauth.isConfigured()) {
            return
        }
        decode(account.userId, account)?.let { stored ->
            oauth.revokeToken(stored.refreshToken)
        }
    }

    private fun refreshWithLease(
        userId: UUID,
        connection: LinkedAccount,
        old: SimklStoredToken,
    ): ActiveSimklConnection? {
        return connections.refreshOrReuse(
            connection,
            unavailable = { null },
            reuse = { current ->
                decode(userId, current)?.let { rotated ->
                    if (rotated.expiresAt == null || !rotated.expiresAt.isAfter(clock.instant())) {
                        throw ConnectionBusyException()
                    }
                    toActive(current, rotated)
                }
            },
        ) { claim ->
            val refreshed =
                try {
                    oauth.refreshToken(old.refreshToken)
                } catch (_: SimklOAuthRejectedException) {
                    simklConnectionServiceLogger.atWarn {
                        message = "Simkl refresh rejected; marking reauthorization required"
                        payload = mapOf("userId" to userId)
                    }
                    connections.markReauthorizationRequired(claim, requireNotNull(claim.refreshLeaseId))
                    connections.releaseRefresh(claim)
                    return@refreshOrReuse null
                }

            val updated =
                SimklStoredToken(
                    accessToken = refreshed.accessToken,
                    refreshToken = refreshed.refreshToken,
                    scope = refreshed.scope,
                    expiresAt = clock.instant().plusSeconds(refreshed.expiresInSeconds),
                    displayName = old.displayName,
                )
            connections.saveRefreshed(
                claim,
                codec.encrypt(updated, credentialContext(userId, claim.externalAccountId)),
            )
            toActive(claim, updated)
        }
    }

    private fun decode(userId: UUID, row: LinkedAccount): SimklStoredToken? = try {
        codec.decrypt<SimklStoredToken>(
            row.credentials,
            credentialContext(userId, row.externalAccountId),
        )
    } catch (_: UnreadablePayloadException) {
        connections.markReauthorizationRequired(row)
        null
    }

    private fun toActive(row: LinkedAccount, stored: SimklStoredToken): ActiveSimklConnection = ActiveSimklConnection(
        connectionId = row.id,
        authorizationGeneration = row.authorizationGeneration,
        canWrite = "media:write" in stored.scope.split(' '),
        credentials =
        SimklCredentials(
            accessToken = stored.accessToken,
        ),
        displayName = stored.displayName,
    )

    private fun credentialContext(userId: UUID, accountId: String) =
        EncryptionContext("simkl:account:$userId:$accountId")
}

// ===== SimklDeviceAuthService.kt =====
private const val SLOW_DOWN_INCREMENT_SECONDS = 5

class SimklDeviceSessionExpiredException : RuntimeException("Simkl authorization code expired. Start again.")

class SimklAuthorizationDeniedException : RuntimeException("Simkl authorization was denied.")

/** Plain class (not `data class`) so `deviceCode` never leaks in `toString()`. */
@JsonIgnoreProperties(ignoreUnknown = true)
class SimklDeviceSessionState(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
)

/**
 * Simkl implementation of [ProviderAuthorizationHandler] backed by the shared [AccountAuthorizationRepository].
 * - Tink-encrypts `device_code` at rest with the user and attempt IDs and wipes it atomically on completion.
 * - Uses atomic Postgres lease claims so concurrent or multi-instance Cloud Run polls never race.
 * - Persists completion receipts (`account_id`) so retried `/complete` calls are idempotent.
 */
@Service
class SimklDeviceAuthService(
    private val authorizations: AccountAuthorizationRepository,
    private val codec: EncryptedJson,
    private val oauth: SimklOAuthClient,
    private val client: SimklAccountClient,
    private val simklConnections: SimklConnectionService,
    private val connections: LinkedAccountRepository,
    private val transactions: TransactionTemplate,
    private val events: ApplicationEventPublisher,
    private val settings: SimklProperties,
) : ProviderAuthorizationHandler {
    override val provider: ServiceProvider = ServiceProvider.simkl

    override fun start(userId: UUID, target: AuthorizedAccount?): ConnectionAuthorization.Pending {
        if (!oauth.isConfigured()) {
            throw ProviderNotConfiguredException()
        }
        val device = oauth.requestDeviceCode()
        val attemptId = Uuid.generateV7().toJavaUuid()
        val state = SimklDeviceSessionState(device.deviceCode, device.userCode, device.verificationUriComplete)
        val encryptedState = codec.encrypt(state, approvalContext(userId, attemptId))
        val created =
            authorizations.create(
                attemptId = attemptId,
                provider = ServiceProvider.simkl,
                userId = userId,
                encryptedState = encryptedState,
                expiresInSeconds = device.expiresInSeconds,
                pollIntervalSeconds = device.intervalSeconds,
                target = target,
            )
        return pendingView(created, state, device.intervalSeconds)
    }

    override fun find(userId: UUID, attemptId: UUID): ConnectionAuthorization? {
        val row = authorizations.find(ServiceProvider.simkl, userId, attemptId) ?: return null
        return toView(userId, row)
    }

    override fun complete(userId: UUID, attemptId: UUID): ConnectionAuthorization? {
        // PostgreSQL decides eligibility and ownership in one update.
        val claimed = authorizations.claim(provider, userId, attemptId, settings.authorizationLease)
            ?: return find(userId, attemptId)
        val leaseId = requireNotNull(claimed.leaseId)
        return releaseOnFailure(release = { authorizations.release(attemptId, leaseId) }) {
            if (!oauth.isConfigured()) {
                throw ProviderNotConfiguredException()
            }
            val state = decodeState(userId, claimed)
            when (val result = oauth.pollDeviceToken(state.deviceCode)) {
                SimklDevicePollResult.Pending -> {
                    val interval = claimed.pollIntervalSeconds
                    authorizations.updateNextPoll(attemptId, leaseId, interval)
                    pendingView(claimed, state, interval)
                }

                SimklDevicePollResult.SlowDown -> {
                    val slower = claimed.pollIntervalSeconds + SLOW_DOWN_INCREMENT_SECONDS
                    authorizations.updateNextPoll(attemptId, leaseId, slower)
                    pendingView(claimed, state, slower)
                }

                SimklDevicePollResult.Expired, SimklDevicePollResult.Denied -> {
                    if (!authorizations.terminatePoll(attemptId, leaseId)) {
                        throw ConnectionBusyException()
                    }
                    if (result == SimklDevicePollResult.Denied) {
                        throw SimklAuthorizationDeniedException()
                    }
                    throw SimklDeviceSessionExpiredException()
                }

                is SimklDevicePollResult.Approved -> link(claimed, result)
            }
        }
    }

    private fun link(claimed: AuthorizationAttempt, result: SimklDevicePollResult.Approved): ConnectionAuthorization {
        val userId = claimed.userId
        val leaseId = requireNotNull(claimed.leaseId)
        val profile = client.fetchUserProfile(result.tokens.accessToken)
        val connectionId =
            requireNotNull(
                transactions.execute {
                    claimed.target?.let { connections.lockReconnectTarget(it, provider, profile.accountId) }
                    val savedId = simklConnections.saveConnection(userId, profile, result.tokens)
                    if (!authorizations.complete(claimed.id, leaseId, savedId)) {
                        throw ConnectionBusyException()
                    }
                    events.publishEvent(SimklLinked(userId))
                    savedId
                },
            )
        return completedView(claimed, connectionId)
    }

    private fun completedView(row: AuthorizationAttempt, accountId: UUID) = ConnectionAuthorization.Completed(
        id = row.id,
        provider = provider,
        expiresAt = row.expiresAt,
        connectionId = accountId,
    )

    override fun cancel(userId: UUID, attemptId: UUID): Boolean =
        authorizations.cancel(ServiceProvider.simkl, userId, attemptId)

    private fun toView(userId: UUID, row: AuthorizationAttempt): ConnectionAuthorization {
        val accountId = row.accountId
        if (accountId != null) {
            return completedView(row, accountId)
        }
        return pendingView(row, decodeState(userId, row), row.pollIntervalSeconds)
    }

    private fun pendingView(
        row: AuthorizationAttempt,
        state: SimklDeviceSessionState,
        intervalSeconds: Int,
    ): ConnectionAuthorization.Pending = ConnectionAuthorization.Pending(
        id = row.id,
        provider = ServiceProvider.simkl,
        expiresAt = row.expiresAt,
        flow =
        DeviceCodeFlow(
            userCode = state.userCode,
            verificationUrl = URI.create(state.verificationUrl),
            pollIntervalSeconds = intervalSeconds,
        ),
    )

    private fun decodeState(userId: UUID, row: AuthorizationAttempt): SimklDeviceSessionState = try {
        codec.decrypt<SimklDeviceSessionState>(
            requireNotNull(row.state),
            approvalContext(userId, row.id),
        )
    } catch (_: UnreadablePayloadException) {
        throw SimklDeviceSessionExpiredException()
    }

    private fun approvalContext(userId: UUID, attemptId: UUID) = EncryptionContext("simkl:approval:$userId:$attemptId")
}

// ===== SimklExceptions.kt =====
class SimklUnauthorizedException : UpstreamServiceException("Simkl access token rejected (401)")

class SimklOAuthRejectedException(message: String) : RuntimeException(message)

class SimklRateLimitException(
    message: String,
    val retryAfterSeconds: Long? = null,
) : RuntimeException(message)

class SimklUpstreamException(
    message: String,
    retryable: Boolean = false,
) : UpstreamServiceException(message, retryable)

// ===== SimklHttpConfiguration.kt =====

/** Authenticated calls share one request budget. Public movie requests carry no bearer token. */
@Configuration(proxyBeanMethods = false)
@ImportHttpServices(group = "simkl-authed", types = [SimklSyncApi::class, SimklWriteApi::class, SimklUsersApi::class])
@ImportHttpServices(group = "simkl-public", types = [SimklCatalogApi::class, SimklRedirectApi::class])
class SimklHttpConfiguration {
    @Bean
    fun simklAuthedHttpGroup(
        interceptor: SimklRequestInterceptor,
        pacing: SimklRequestPacing,
    ): RestClientHttpServiceGroupConfigurer = RestClientHttpServiceGroupConfigurer { groups ->
        groups.filterByName("simkl-authed").forEachClient { _, builder ->
            builder.requestInterceptor(interceptor)
            builder.requestInterceptor(pacing)
        }
    }

    @Bean
    fun simklPublicHttpGroup(interceptor: SimklRequestInterceptor): RestClientHttpServiceGroupConfigurer =
        RestClientHttpServiceGroupConfigurer { groups ->
            groups.filterByName("simkl-public").forEachClient { _, builder ->
                builder.requestInterceptor(interceptor)
            }
        }
}

/** Appends Simkl's required `client_id`, `app-name`, `app-version`, and `User-Agent` to every request. */
@Component
class SimklRequestInterceptor(settings: SimklProperties) : ClientHttpRequestInterceptor {
    private val userAgent = "${settings.appName}/${settings.appVersion}"

    private val parameters = mapOf(
        "client_id" to settings.clientId.trim(),
        "app-name" to settings.appName,
        "app-version" to settings.appVersion,
    ).mapValues { (_, value) -> UriUtils.encodeQueryParam(value, StandardCharsets.UTF_8) }

    override fun intercept(
        request: HttpRequest,
        body: ByteArray,
        execution: ClientHttpRequestExecution,
    ): ClientHttpResponse {
        val builder = UriComponentsBuilder.fromUri(request.uri)
        parameters.forEach { (key, value) -> builder.replaceQueryParam(key, value) }
        val enrichedUri = builder.build(true).toUri()
        val wrapped =
            object : HttpRequestWrapper(request) {
                override fun getURI(): URI = enrichedUri
            }
        wrapped.headers.set(HttpHeaders.USER_AGENT, userAgent)
        return execution.execute(wrapped, body)
    }
}

/** Outbound Resilience4j rate limiter for `simkl-authed`, exported to Micrometer. */
@Component
class SimklRequestPacing(
    settings: SimklProperties,
    registry: RateLimiterRegistry,
) : ClientHttpRequestInterceptor by RateLimitingInterceptor(
    limiter = registry.rateLimiter(
        "simkl-authed",
        RateLimiterConfig
            .custom()
            .limitForPeriod(1)
            .limitRefreshPeriod(settings.requestInterval)
            .timeoutDuration(settings.requestWaitTimeout)
            .build(),
    ),
    onRateLimited = { SimklRateLimitException("Simkl authenticated request budget is busy") },
)

// ===== SimklIdsDto.kt =====
@JsonIgnoreProperties(ignoreUnknown = true)
internal data class SimklIdsDto(
    val simkl: Long,
    val slug: String? = null,
    val imdb: String? = null,
    val tmdb: String? = null,
)

internal fun parseTmdbIdOrNull(raw: String?): Long? = raw?.trim()?.toLongOrNull()?.takeIf { it > 0L }

// ===== SimklLookup.kt =====
@Service
class SimklLookup internal constructor(
    private val api: SimklRedirectApi,
    private val clock: Clock,
) {
    fun byTmdb(id: Long) = lookup { api.redirectByTmdb(id) }
    fun byImdb(id: String) = lookup { api.redirectByImdb(id) }

    private fun lookup(request: () -> ResponseEntity<Void>): Long? = try {
        val response = simklRequest(clock, request)
        response.headers.location?.path?.substringAfter("/movies/", "")?.substringBefore('/')?.toLongOrNull()?.takeIf {
            it >
                0
        }
    } catch (_: HttpClientErrorException.NotFound) {
        null
    }
}

// ===== SimklMovieDetail.kt =====
data class SimklMovieDetail(
    val simklId: Long,
    val title: String? = null,
    val year: Int? = null,
    val recommendations: List<SimklRecommendedMovie> = emptyList(),
    val similar: List<SimklRecommendedMovie> = emptyList(),
    val slug: String? = null,
    val imdbId: String? = null,
    val fanartPath: String? = null,
    val logoPath: String? = null,
    val posterPath: String? = null,
    val releasedDate: LocalDate? = null,
    val youtubeTrailerKey: String? = null,
    val runtimeMinutes: Int? = null,
    val genres: List<String> = emptyList(),
    val director: String? = null,
    val overview: String? = null,
    val originalLanguage: String? = null,
    val country: String? = null,
    val certification: String? = null,
    val tmdbId: Long? = null,
)

data class SimklRecommendedMovie(
    val simklId: Long,
    val slug: String? = null,
    val title: String,
    val year: Int? = null,
    val fanartPath: String? = null,
    val logoPath: String? = null,
)

// ===== SimklMovieEnrichment.kt =====
private val simklMovieEnrichmentLogger = KotlinLogging.logger("vault.medialibrary.SimklMovieEnrichment")

@Service
class SimklMovieEnrichment(
    settings: WatchlistProperties,
    private val catalog: SimklCatalogClient,
    private val movieCatalog: MovieCatalog,
    private val queries: WatchlistQueries,
    @Qualifier("applicationTaskExecutor")
    private val executor: AsyncTaskExecutor,
) {
    private val detailSemaphore = Semaphore(settings.detailConcurrency)

    private val running = ConcurrentHashMap<Long, CompletableFuture<Boolean>>()
    private val missing = cooldown(settings.metadata.missing)
    private val failed = cooldown(settings.metadata.failed)

    private fun cooldown(duration: Duration) = CacheBuilder
        .newBuilder()
        .maximumSize(10_000)
        .expireAfterWrite(duration)
        .build<Long, Boolean>()

    fun enrich(userId: UUID, ids: Set<UUID>): CompletableFuture<Int> {
        val tasks = queries.missingMovieDetails(userId, ids).map(::schedule)
        return CompletableFuture.allOf(*tasks.toTypedArray()).thenApply { tasks.count { it.join() } }
    }

    private fun schedule(id: Long): CompletableFuture<Boolean> {
        val task = running.computeIfAbsent(id) {
            executor.submitCompletable<Boolean> {
                if (missing.getIfPresent(id) != null || failed.getIfPresent(id) != null) {
                    return@submitCompletable false
                }
                detailSemaphore.acquire()
                try {
                    fetchAndStore(id)
                } finally {
                    detailSemaphore.release()
                }
            }
        }
        return task.whenComplete { _, _ -> running.remove(id, task) }
    }

    private fun fetchAndStore(id: Long): Boolean {
        val detail = try {
            catalog.fetchMovieDetail(id)
        } catch (ex: RuntimeException) {
            failed.put(id, true)
            simklMovieEnrichmentLogger.atDebug {
                message = "Simkl movie detail fetch failed"
                payload = mapOf("simklId" to id, "errorType" to ex.javaClass.simpleName)
            }
            return false
        }
        if (detail == null) {
            missing.put(id, true)
            return false
        }
        return try {
            movieCatalog.contribute(
                detail.contribution(),
            )
            true
        } catch (_: MovieConflictException) {
            failed.put(id, true)
            simklMovieEnrichmentLogger.warn { "Skipping conflicting Simkl movie details" }
            false
        }
    }
}

fun SimklMovieDetail.contribution() = MovieContribution(
    source = MetadataSource.SIMKL,
    identifiers = simklMovieIdentifiers(simklId, tmdbId, imdbId),
    metadata = MovieMetadata(
        title = title, year = year,
        releasedDate = releasedDate,
        runtimeMinutes = runtimeMinutes,
        director = director,
        genres = genres,
        overview = overview,
        originalLanguage = originalLanguage,
        country = country,
        certification = certification,
        backdropUrl = SimklMovieUrls.backdrop(fanartPath),
        posterUrl = SimklMovieUrls.poster(posterPath),
        logoUrl = SimklMovieUrls.logo(logoPath),
        youtubeTrailerKey = youtubeTrailerKey,
    ),
    simklSlug = slug,
    schemaVersion = SIMKL_METADATA_SCHEMA_VERSION,
)

// ===== SimklMovies.kt =====
internal fun simklMovieIdentifiers(simklId: Long, tmdbId: Long?, imdbId: String?): List<ExternalMovieId> = buildList {
    add(ExternalMovieId.Simkl(simklId))
    tmdbId?.let { add(ExternalMovieId.Tmdb(it)) }
    ExternalMovieId.imdbOrNull(imdbId)?.let(::add)
}

internal const val SIMKL_METADATA_SCHEMA_VERSION = 1

object SimklMovieUrls {
    fun poster(path: String?) = image("posters", path, "w.webp")
    fun backdrop(path: String?) = image("fanart", path, "mobile.webp")
    fun logo(path: String?) = image("logos", path, "w.avif")

    private fun image(kind: String, path: String?, suffix: String): String? =
        path?.takeIf { it.isNotBlank() }?.let { "https://simkl.in/$kind/${it}_$suffix" }
}

// ===== SimklOAuthClient.kt =====
private val simklOAuthClientLogger = KotlinLogging.logger("vault.medialibrary.SimklOAuthClient")

private const val DEFAULT_ACCESS_TOKEN_TTL_SECONDS = 604_800L
private const val DEFAULT_DEVICE_EXPIRES_SECONDS = 900L
private const val DEFAULT_POLL_INTERVAL_SECONDS = 5
private const val READ_SCOPE = "media:read"

/**
 * Standards-compliant Simkl AUTH V2 OAuth 2.0 client built on Nimbus `oauth2-oidc-sdk`:
 * - RFC 8414 discovery via `https://simkl.com/.well-known/oauth-authorization-server`
 * - RFC 8628 Device Authorization Grant (`DeviceAuthorizationRequest` + `DeviceCodeGrant`)
 * - RFC 6749 Refresh Token Grant (`RefreshTokenGrant`)
 * - RFC 7009 Token Revocation (`TokenRevocationRequest`)
 */
@Service
class SimklOAuthClient(private val settings: SimklProperties) {
    private val userAgent = "${settings.appName}/${settings.appVersion}"
    private val timeoutMs = settings.requestTimeout.toMillis().toInt()

    @Volatile
    private var cachedMetadata: AuthorizationServerMetadata? = null

    fun isConfigured(): Boolean = settings.configured

    fun clientId(): String = settings.clientId.trim()

    /** Starts an RFC 8628 Device / PIN authorization flow. */
    fun requestDeviceCode(): SimklDeviceCodeResponse = executeOAuth("device authorization") {
        val meta = metadata()
        val endpoint =
            meta.deviceAuthorizationEndpointURI
                ?: throw SimklUpstreamException("Simkl OAuth discovery missing device endpoint")
        val request =
            DeviceAuthorizationRequest
                .Builder(ClientID(clientId()))
                .endpointURI(endpoint)
                .scope(Scope.parse(settings.scope))
                .build()
        val parsed = DeviceAuthorizationResponse.parse(configure(request.toHTTPRequest()).send())
        if (!parsed.indicatesSuccess()) {
            val err = parsed.toErrorResponse().errorObject
            oauthFailure(err.code, err.httpStatusCode)
        }
        val success = parsed.toSuccessResponse()
        val verificationUriComplete =
            success.verificationURIComplete?.toString()
                ?: UriComponentsBuilder
                    .fromUri(success.verificationURI)
                    .queryParam("user_code", success.userCode.value)
                    .build()
                    .encode()
                    .toUriString()
        val approval = URI.create(verificationUriComplete)
        if (approval.scheme != "https" || approval.host == null || approval.userInfo != null ||
            success.userCode.value.isBlank() || success.deviceCode.value.isBlank()
        ) {
            throw SimklUpstreamException("Invalid Simkl device approval instructions")
        }
        SimklDeviceCodeResponse(
            deviceCode = success.deviceCode.value,
            userCode = success.userCode.value,
            verificationUriComplete = verificationUriComplete,
            expiresInSeconds = success.lifetime.takeIf { it > 0L } ?: DEFAULT_DEVICE_EXPIRES_SECONDS,
            intervalSeconds = success.interval.toInt().takeIf { it > 0 } ?: DEFAULT_POLL_INTERVAL_SECONDS,
        )
    }

    /** Polls the RFC 8628 token endpoint with `DeviceCodeGrant`. */
    fun pollDeviceToken(deviceCode: String): SimklDevicePollResult = executeOAuth("device token poll") {
        val meta = metadata()
        val request =
            TokenRequest
                .Builder(
                    meta.tokenEndpointURI,
                    ClientID(clientId()),
                    DeviceCodeGrant(NimbusDeviceCode(deviceCode)),
                ).build()
        val parsed = TokenResponse.parse(configure(request.toHTTPRequest()).send())
        if (parsed.indicatesSuccess()) {
            return@executeOAuth SimklDevicePollResult.Approved(toSimklTokenResponse(parsed.toSuccessResponse()))
        }
        val err = parsed.toErrorResponse().errorObject
        when (err.code) {
            DeviceAuthorizationGrantError.AUTHORIZATION_PENDING.code -> SimklDevicePollResult.Pending
            DeviceAuthorizationGrantError.SLOW_DOWN.code -> SimklDevicePollResult.SlowDown
            DeviceAuthorizationGrantError.EXPIRED_TOKEN.code -> SimklDevicePollResult.Expired
            NimbusOAuth2Error.ACCESS_DENIED.code -> SimklDevicePollResult.Denied
            else -> oauthFailure(err.code, err.httpStatusCode)
        }
    }

    /** Exchanges a sliding refresh token for a fresh 7-day access token (`RefreshTokenGrant`). */
    fun refreshToken(refreshToken: String): SimklTokenResponse = executeOAuth("token refresh") {
        val meta = metadata()
        val request =
            TokenRequest
                .Builder(
                    meta.tokenEndpointURI,
                    ClientID(clientId()),
                    RefreshTokenGrant(RefreshToken(refreshToken)),
                ).build()
        val parsed = TokenResponse.parse(configure(request.toHTTPRequest()).send())
        if (!parsed.indicatesSuccess()) {
            val err = parsed.toErrorResponse().errorObject
            if (err.code == NimbusOAuth2Error.INVALID_GRANT.code) {
                throw SimklOAuthRejectedException(
                    "Simkl refresh token was rejected (${err.httpStatusCode})",
                )
            }
            oauthFailure(err.code, err.httpStatusCode)
        }
        toSimklTokenResponse(parsed.toSuccessResponse(), fallbackRefreshToken = refreshToken)
    }

    /** Politely revokes a Simkl grant on disconnect (RFC 7009). Best-effort; ignores errors. */
    fun revokeToken(refreshToken: String) {
        try {
            val endpoint = metadata().revocationEndpointURI ?: return
            val request = TokenRevocationRequest(endpoint, ClientID(clientId()), RefreshToken(refreshToken))
            configure(request.toHTTPRequest()).send()
        } catch (ex: Exception) {
            simklOAuthClientLogger.atDebug {
                message = "Simkl token revocation failed (ignored)"
                payload = mapOf("errorType" to ex.javaClass.simpleName)
            }
        }
    }

    private fun oauthFailure(code: String?, status: Int): Nothing {
        when (code) {
            "invalid_client", "invalid_scope", "unauthorized_client" ->
                throw SimklUpstreamException(
                    "Simkl application registration or scope is invalid. Contact the operator.",
                )

            "invalid_request", "unsupported_grant_type" ->
                throw SimklUpstreamException("Simkl rejected the OAuth request. Check the integration.")

            else -> throw SimklUpstreamException(
                "Simkl authorization failed",
                retryable = status >= 500 || code == "temporarily_unavailable",
            )
        }
    }

    private inline fun <T> executeOAuth(operation: String, block: () -> T): T = try {
        block()
    } catch (ex: SimklOAuthRejectedException) {
        throw ex
    } catch (ex: SimklUpstreamException) {
        throw ex
    } catch (ex: Exception) {
        simklOAuthClientLogger.atWarn {
            message = "Simkl OAuth request failed"
            payload = mapOf("operation" to operation, "errorType" to ex.javaClass.simpleName)
        }
        throw SimklUpstreamException("Simkl OAuth request failed; retry shortly", retryable = ex is IOException)
    }

    private fun metadata(): AuthorizationServerMetadata {
        cachedMetadata?.let {
            return it
        }
        synchronized(this) {
            cachedMetadata?.let {
                return it
            }
            val resolved =
                AuthorizationServerMetadata.resolve(
                    Issuer(settings.issuer.toString()),
                    ::configure,
                )
            val device = resolved.deviceAuthorizationEndpointURI
                ?: throw SimklUpstreamException("Simkl discovery missing device endpoint")
            val token = resolved.tokenEndpointURI
                ?: throw SimklUpstreamException("Simkl discovery missing token endpoint")
            for (endpoint in listOfNotNull(device, token, resolved.revocationEndpointURI)) {
                requireHttpBaseUri(endpoint, "Simkl OAuth endpoint")
                require(endpoint.scheme == "https" || endpoint.host in setOf("localhost", "127.0.0.1", "[::1]"))
            }
            cachedMetadata = resolved
            return resolved
        }
    }

    private fun configure(httpRequest: HTTPRequest): HTTPRequest = httpRequest.apply {
        connectTimeout = timeoutMs
        readTimeout = timeoutMs
        followRedirects = false
        setHeader(HttpHeaders.USER_AGENT, userAgent)
    }

    private fun toSimklTokenResponse(
        response: AccessTokenResponse,
        fallbackRefreshToken: String? = null,
    ): SimklTokenResponse {
        val tokens = response.tokens
        val accessToken = tokens.accessToken.value.takeIf(String::isNotBlank)
            ?: throw SimklUpstreamException("Simkl token response missing access token")
        val refreshToken =
            tokens.refreshToken?.value?.takeIf(String::isNotBlank)
                ?: fallbackRefreshToken
                ?: throw SimklUpstreamException("Simkl token response missing refresh_token")
        val lifetime = tokens.accessToken.lifetime.takeIf { it > 0L } ?: DEFAULT_ACCESS_TOKEN_TTL_SECONDS
        val scope = tokens.accessToken.scope ?: Scope.parse(settings.scope)
        if (!scope.contains(READ_SCOPE)) {
            throw SimklUpstreamException("Simkl did not grant media read access")
        }
        return SimklTokenResponse(
            accessToken = accessToken,
            refreshToken = refreshToken,
            expiresInSeconds = lifetime,
            scope = scope.toString(),
        )
    }
}

// ===== SimklPlaybackCheckin.kt =====
@Component
class SimklPlaybackCheckin(private val writer: WatchStatusWriter) : PlaybackCheckin {
    override fun record(userId: UUID, movieId: UUID) {
        Thread.startVirtualThread {
            try {
                writer.checkin(userId, movieId)
            } catch (_: RuntimeException) {
                // A best-effort check-in cannot revoke an issued playback ticket.
            }
        }
    }
}

// ===== SimklProperties.kt =====
private const val DEFAULT_REQUEST_TIMEOUT_SECONDS = 10L
private const val DEFAULT_REQUEST_INTERVAL_MILLIS = 110L
private const val DEFAULT_REQUEST_WAIT_TIMEOUT_SECONDS = 5L

@Validated
@ConfigurationProperties("app.simkl")
class SimklProperties(
    val issuer: URI = URI.create("https://simkl.com"),
    val clientId: String = "",
    @field:NotBlank
    val appName: String = "vault-local",
    @field:NotBlank
    val appVersion: String = "1.0",
    @field:NotBlank
    val scope: String = "media:read media:write",
    val writeInterval: Duration = Duration.ofMillis(1050),
    val writeLockoutDuration: Duration = Duration.ofSeconds(20),
    val authorizationLease: Duration = Duration.ofMinutes(1),
    val requestTimeout: Duration = Duration.ofSeconds(DEFAULT_REQUEST_TIMEOUT_SECONDS),
    val requestInterval: Duration = Duration.ofMillis(DEFAULT_REQUEST_INTERVAL_MILLIS),
    val requestWaitTimeout: Duration = Duration.ofSeconds(DEFAULT_REQUEST_WAIT_TIMEOUT_SECONDS),
) {
    val configured: Boolean get() = clientId.isNotBlank()

    init {
        require("media:read" in scope.split(" "))
        require(writeInterval.toMillis() >= 1 && writeLockoutDuration.seconds >= 1)

        requireHttpBaseUri(issuer, "app.simkl.issuer")
        require(requestTimeout.toMillis() in 1L..Int.MAX_VALUE.toLong()) {
            "app.simkl.request-timeout must be between 1ms and ${Int.MAX_VALUE}ms"
        }
        require(requestInterval >= Duration.ofMillis(1)) {
            "app.simkl.request-interval must be at least 1ms"
        }
        require(requestWaitTimeout >= requestInterval) {
            "app.simkl.request-wait-timeout must be at least app.simkl.request-interval"
        }
    }
}

// ===== SimklRedirectApi.kt =====
internal interface SimklRedirectApi {
    @GetExchange("/redirect?to=simkl&type=movie")
    fun redirectByTmdb(@RequestParam tmdb: Long): ResponseEntity<Void>

    @GetExchange("/redirect?to=simkl&type=movie")
    fun redirectByImdb(@RequestParam imdb: String): ResponseEntity<Void>
}

// ===== SimklRefreshCoordinator.kt =====
data class SimklLinked(val userId: UUID)

private val simklRefreshCoordinatorLogger = KotlinLogging.logger("vault.medialibrary.SimklRefreshCoordinator")

@Service
class SimklRefreshCoordinator(
    private val repository: WatchStatusRepository,
    private val sync: SimklWatchRefresh,
    @Qualifier("applicationTaskExecutor")
    private val executor: AsyncTaskExecutor,
    private val clock: Clock,
) {
    private val running = ConcurrentHashMap<UUID, CompletableFuture<WatchlistRefresh>>()
    private val retryAt = CacheBuilder.newBuilder().expireAfterWrite(Duration.ofHours(25)).build<UUID, Instant>()

    @EventListener
    fun signedIn(event: InteractiveAuthenticationSuccessEvent) {
        val user = event.authentication.principal as? AppPrincipal ?: return
        startInBackground(user.userId)
    }

    @TransactionalEventListener
    fun linked(event: SimklLinked) {
        startInBackground(event.userId, force = true)
    }

    private fun startInBackground(userId: UUID, force: Boolean = false) {
        // Even task rejection must not turn successful authentication into a failed login.
        runCatching { refreshAsync(userId, force) }
            .onFailure { simklRefreshCoordinatorLogger.warn { "Could not schedule watchlist refresh" } }
    }

    fun refreshAsync(userId: UUID, force: Boolean = false): CompletableFuture<WatchlistRefresh> {
        val job = running.computeIfAbsent(userId) {
            executor.submitCompletable<WatchlistRefresh> {
                val account =
                    repository.watchlistAccount(userId) ?: return@submitCompletable WatchlistRefresh(null, null)
                if (account.reconnectRequired) {
                    throw ConnectionReauthorizationRequiredException()
                }
                if (!force && sync.isFresh(account.lastCheckedAt)) {
                    return@submitCompletable account.snapshot()
                }
                val remaining = retryAt.getIfPresent(account.id)?.let { Duration.between(clock.instant(), it) }
                if (remaining != null && remaining.isPositive) {
                    throw SimklRateLimitException("Simkl rate limit reached", remaining.toSecondsCeiling())
                }
                try {
                    sync.refresh(userId, force) ?: throw ConnectionReauthorizationRequiredException()
                    retryAt.invalidate(account.id)
                    val current = repository.watchlistAccount(userId)
                    if (current?.reconnectRequired == true) {
                        throw ConnectionReauthorizationRequiredException()
                    }
                    current?.snapshot() ?: WatchlistRefresh(null, null)
                } catch (ex: SimklRateLimitException) {
                    retryAt.put(account.id, clock.instant().plusSeconds(ex.retryAfterSeconds ?: 60))
                    throw ex
                }
            }
        }
        // A fast task can already be complete. Register cleanup only after map insertion.
        // Cancellation of a single HTTP response must not cancel shared cleanup.
        return job
            .whenComplete { _, error ->
                if (running.remove(userId, job) && error != null) {
                    simklRefreshCoordinatorLogger.warn {
                        "Watchlist refresh failed (${(error.cause ?: error).javaClass.simpleName})"
                    }
                }
            }.copy()
    }
}

private fun WatchlistAccount.snapshot() = WatchlistRefresh(revision, lastCheckedAt?.toInstant())

// ===== SimklRequest.kt =====
@JsonIgnoreProperties(ignoreUnknown = true)
private data class SimklError(val error: String?)

internal fun HttpClientErrorException.simklError(): String? =
    runCatching { getResponseBodyAs(SimklError::class.java)?.error }.getOrNull()

internal inline fun <T> simklRequest(clock: Clock, block: () -> T): T = try {
    block()
} catch (_: HttpClientErrorException.Unauthorized) {
    throw SimklUnauthorizedException()
} catch (ex: HttpClientErrorException.TooManyRequests) {
    val wait = ex.responseHeaders
        ?.getFirst(HttpHeaders.RETRY_AFTER)
        ?.let { parseRetryAfterOrNull(it, clock) }
        ?.toSecondsCeiling()
    val retry = wait ?: when (ex.simklError()) {
        "rate_limit" -> 1L

        "user_limit_exceeded", "app_limit_exceeded" -> {
            val now = clock.instant().atZone(ZoneId.of("America/New_York"))
            val reset = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
            Duration.between(now, reset).toSecondsCeiling()
        }

        else -> 60L
    }
    throw SimklRateLimitException("Simkl rate limit reached", retry.coerceIn(1, Duration.ofHours(25).seconds))
} catch (ex: HttpClientErrorException) {
    throw ex
} catch (_: RestClientException) {
    throw SimklUpstreamException("Simkl request failed or returned invalid data", retryable = true)
}

// ===== SimklSyncApis.kt =====

/** Authenticated Simkl sync endpoints (`simkl-authed` HTTP service group). */
internal interface SimklSyncApi {
    @GetExchange("/sync/activities")
    fun activities(@RequestHeader(HttpHeaders.AUTHORIZATION) authorization: String): SimklActivitiesDto?

    @GetExchange("/sync/all-items/movies")
    fun allMovies(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @RequestParam(name = "date_from", required = false)
        dateFrom: String? = null,
    ): SimklAllMoviesDto?

    @GetExchange("/sync/all-items/movies?extended=simkl_ids_only")
    fun allMovieIds(@RequestHeader(HttpHeaders.AUTHORIZATION) authorization: String): SimklMovieIdsDto?

    @GetExchange("/sync/all-items/movies/{status}")
    fun moviesByStatus(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @PathVariable
        status: String,
        @RequestParam(name = "date_from", required = false)
        dateFrom: String?,
    ): SimklAllMoviesDto?

    @GetExchange("/sync/all-items/movies/{status}?extended=simkl_ids_only")
    fun idsByStatus(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @PathVariable
        status: String,
    ): SimklMovieIdsDto?
}

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class SimklActivitiesDto(
    @param:JsonProperty(value = "all", required = true)
    val all: String?,
    val movies: MoviesActivitiesDto,
) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    data class MoviesActivitiesDto(
        @param:JsonProperty(value = "all", required = true)
        val all: String?,
        @param:JsonProperty(value = "plantowatch", required = true)
        val planned: String?,
        @param:JsonProperty(value = "completed", required = true)
        val completed: String?,
        @param:JsonProperty(value = "dropped", required = true)
        val dropped: String?,
        @param:JsonProperty(value = "removed_from_list", required = true)
        val removed: String?,
    )
}

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class SimklAllMoviesDto(val movies: List<EntryDto>? = null) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    data class EntryDto(
        val status: String? = null,
        @param:JsonProperty("added_to_watchlist_at")
        val addedToWatchlistAt: String? = null,
        @param:JsonProperty("last_watched_at")
        val lastWatchedAt: String? = null,
        val movie: MovieDto,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class MovieDto(
        val title: String,
        val year: Int? = null,
        val poster: String? = null,
        val ids: SimklIdsDto,
    )
}

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class SimklMovieIdsDto(val movies: List<EntryDto>? = null) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    data class EntryDto(val movie: MovieIdHolder)

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class MovieIdHolder(val ids: SimklIdsDto)
}

// ===== SimklSyncClient.kt =====
@Service
class SimklSyncClient internal constructor(
    private val syncApi: SimklSyncApi,
    private val clock: Clock,
) {
    fun fetchActivities(creds: SimklCredentials): SimklActivities {
        val dto = simklRequest(clock) { syncApi.activities(bearer(creds.accessToken)) }
            ?: throw SimklUpstreamException("Missing Simkl activity response")
        val movies = dto.movies
        val all = timestamp(dto.all)
        val movie = timestamp(movies.all)
        if (movie != null && (all == null || movie.isAfter(all))) {
            throw SimklUpstreamException("Inconsistent Simkl activity")
        }
        for (value in listOfNotNull(movies.planned, movies.completed, movies.dropped, movies.removed)) {
            if (movie == null || requireNotNull(timestamp(value)).isAfter(movie)) {
                throw SimklUpstreamException("Inconsistent Simkl movie activity")
            }
        }
        return SimklActivities(dto.all, movies.all, movies.planned, movies.completed, movies.dropped, movies.removed)
    }

    fun fetchMovies(creds: SimklCredentials, dateFrom: String? = null): List<SimklMovieListItem> {
        val auth = bearer(creds.accessToken)
        val movies = byStatus(creds) { status ->
            val dto = if (status == null) {
                syncApi.allMovies(auth, dateFrom)
            } else {
                syncApi.moviesByStatus(auth, status.code, dateFrom)
            }
            val entries = dto?.movies ?: throw SimklUpstreamException("Missing Simkl movies")
            entries.map { entry ->
                val item = toMovie(entry)
                if (status != null && item.status != status) {
                    throw SimklUpstreamException("Unexpected Simkl movie bucket")
                }
                item
            }
        }
        if (movies.mapTo(hashSetOf()) { it.simklId }.size != movies.size) {
            throw SimklUpstreamException("Duplicate Simkl movie")
        }
        return movies
    }

    fun trackedMovieIds(creds: SimklCredentials): Set<Long> {
        val auth = bearer(creds.accessToken)
        val ids = byStatus(creds) { status ->
            val dto = if (status == null) {
                syncApi.allMovieIds(auth)
            } else {
                syncApi.idsByStatus(auth, status.code)
            }
            dto?.movies?.map { it.movie.ids.simkl } ?: throw SimklUpstreamException("Missing Simkl membership")
        }
        val unique = ids.toSet()
        if (unique.size != ids.size || unique.any { it <= 0 }) {
            throw SimklUpstreamException("Invalid Simkl membership")
        }
        return unique
    }

    private fun <T> byStatus(creds: SimklCredentials, fetch: (SimklMovieStatus?) -> List<T>): List<T> = try {
        simklRequest(clock) { fetch(null) }
    } catch (ex: HttpClientErrorException.BadRequest) {
        if (ex.simklError() != "max_items") {
            throw ex
        }
        // A move between two buckets during the split could otherwise look like a deletion.
        val before = fetchActivities(creds).moviesAll
        val result = SimklMovieStatus.entries.flatMap { status ->
            try {
                simklRequest(clock) { fetch(status) }
            } catch (failure: HttpClientErrorException.BadRequest) {
                if (failure.simklError() == "max_items") {
                    throw SimklUpstreamException("Simkl movie list exceeds the per-status limit for " + status.code)
                }
                throw failure
            }
        }
        if (before != fetchActivities(creds).moviesAll) {
            throw SimklUpstreamException("Simkl movies changed during split import", retryable = true)
        }
        result
    }

    private fun toMovie(entry: SimklAllMoviesDto.EntryDto): SimklMovieListItem {
        val movie = entry.movie
        val status =
            SimklMovieStatus.entries.find { it.code == entry.status }
                ?: throw SimklUpstreamException("Unsupported Simkl movie status")
        if (movie.ids.simkl <= 0L || movie.title.isBlank()) {
            throw SimklUpstreamException("Invalid Simkl movie")
        }
        return SimklMovieListItem(
            simklId = movie.ids.simkl,
            status = status,
            slug = movie.ids.slug?.takeIf { it.isNotBlank() },
            imdbId = movie.ids.imdb?.takeIf { it.isNotBlank() },
            title = movie.title,
            year = movie.year,
            posterPath = artworkPath(movie.poster),
            addedAt = timestamp(entry.addedToWatchlistAt),
            watchedAt = timestamp(entry.lastWatchedAt),
            tmdbId = parseTmdbIdOrNull(movie.ids.tmdb),
        )
    }

    private fun timestamp(raw: String?): OffsetDateTime? = try {
        raw?.let(OffsetDateTime::parse)
    } catch (_: DateTimeParseException) {
        throw SimklUpstreamException("Invalid Simkl timestamp")
    }

    private fun bearer(accessToken: String): String = "Bearer $accessToken"
}

// ===== SimklSyncModels.kt =====

/** Secret-bearing types intentionally use plain classes so tokens never leak via generated `toString()`. */
class SimklCredentials(val accessToken: String)

data class SimklActivities(
    val all: String?,
    val moviesAll: String?,
    val planned: String? = null,
    val completed: String? = null,
    val dropped: String? = null,
    val removed: String? = null,
)

data class SimklMovieListItem(
    val simklId: Long,
    val status: SimklMovieStatus,
    val slug: String?,
    val imdbId: String?,
    val title: String,
    val year: Int?,
    val posterPath: String?,
    val addedAt: OffsetDateTime?,
    val watchedAt: OffsetDateTime? = null,
    val tmdbId: Long? = null,
)

enum class SimklMovieStatus(val code: String) {
    PLAN_TO_WATCH("plantowatch"),
    COMPLETED("completed"),
    DROPPED("dropped"),
}

// ===== SimklUserProfile.kt =====
data class SimklUserProfile(
    val accountId: String,
    val displayName: String?,
)

// ===== SimklWatchPublisher.kt =====
private val simklWatchPublisherLogger = KotlinLogging.logger("vault.medialibrary.SimklWatchPublisher")

/** Commit catalog changes, watch statuses and the provider checkpoint together, after all remote reads. */
@Service
class SimklWatchPublisher(
    private val repository: WatchStatusRepository,
    private val movieCatalog: MovieCatalog,
    private val clock: Clock,
) {
    @Transactional
    fun publish(
        accountId: UUID,
        generation: UUID,
        current: WatchStatusSyncState?,
        activities: SimklActivities,
        items: List<SimklMovieListItem>,
        membership: Set<Long>?,
        changed: Boolean,
    ) {
        val checkedAt = clock.instant().atOffset(ZoneOffset.UTC)
        if (!repository.lockForPublication(accountId, generation, current)) {
            return
        }
        if (current?.activity == activities) {
            repository.touchCheckedAt(accountId, checkedAt)
            return
        }
        val resolved = if (items.isEmpty()) {
            emptyList()
        } else {
            movieCatalog.contributeBatch(items.map(::contribution))
        }
        val statuses = items.zip(resolved).mapNotNull { (item, movieId) ->
            movieId?.let { watchStatus(item, it) }
        }
        if (statuses.isNotEmpty()) {
            repository.upsertWatchStatuses(accountId, statuses)
        }
        if (statuses.size != items.size) {
            // Record the check for throttling, but replay this delta on the next refresh.
            repository.touchCheckedAt(accountId, checkedAt, changed = statuses.isNotEmpty())
            simklWatchPublisherLogger.warn {
                "Deferred watchlist reconciliation for ${items.size - statuses.size} conflicting movies"
            }
            return
        }
        membership?.let { repository.retainOnlySimklIds(accountId, it) }
        repository.saveSyncState(accountId, activities, checkedAt, changed = changed)
    }

    private fun contribution(item: SimklMovieListItem) = MovieContribution(
        source = MetadataSource.SIMKL_LIST,
        identifiers = simklMovieIdentifiers(item.simklId, item.tmdbId, item.imdbId),
        metadata = MovieMetadata(
            title = item.title,
            year = item.year,
            posterUrl = SimklMovieUrls.poster(item.posterPath),
        ),
        simklSlug = item.slug,
    )

    private fun watchStatus(item: SimklMovieListItem, mediaId: UUID): WatchStatusUpsert = WatchStatusUpsert(
        mediaId = mediaId,
        status = when (item.status) {
            SimklMovieStatus.PLAN_TO_WATCH -> WatchStatus.PLAN_TO_WATCH
            SimklMovieStatus.COMPLETED -> WatchStatus.WATCHED
            SimklMovieStatus.DROPPED -> WatchStatus.DROPPED
        },
        addedAt = item.addedAt,
        watchedAt = item.watchedAt,
    )
}

// ===== SimklWatchRefresh.kt =====
@Service
class SimklWatchRefresh(
    private val settings: WatchlistProperties,
    private val client: SimklSyncClient,
    private val connections: SimklAccountAccess,
    private val repository: WatchStatusRepository,
    private val publisher: SimklWatchPublisher,
    private val clock: Clock,
) {
    private val accountLocks = Striped.lock(256)

    fun refresh(userId: UUID, force: Boolean = false): ActiveSimklConnection? {
        val active = connections.getValidConnection(userId) ?: return null
        try {
            ensureSynced(active, force)
            return active
        } catch (_: SimklUnauthorizedException) {
            val refreshed = connections.getValidConnection(userId, rejected = active) ?: return null
            return try {
                ensureSynced(refreshed, force)
                refreshed
            } catch (_: SimklUnauthorizedException) {
                connections.markReauthorizationRequired(userId, refreshed)
                null
            }
        }
    }

    private fun ensureSynced(active: ActiveSimklConnection, force: Boolean) {
        val accountId = active.connectionId
        val creds = active.credentials

        val lock = accountLocks.get(accountId)
        lock.withLock {
            val current = repository.getSyncState(accountId)
            if (!force && isFresh(current?.lastCheckedAt)) {
                return
            }

            val activities = client.fetchActivities(creds)
            val previous = current?.activity
            val change = activities.changesSince(previous)
            val items = when (change) {
                MovieChanges.INITIAL -> client.fetchMovies(creds)
                MovieChanges.STATUSES, MovieChanges.BOTH -> client.fetchMovies(creds, previous?.all)
                MovieChanges.REMOVALS, MovieChanges.NONE -> emptyList()
            }
            // Only a complete inventory can authorize deletions. A delta never can.
            val membership = when (change) {
                MovieChanges.INITIAL -> items.mapTo(mutableSetOf()) { it.simklId }
                MovieChanges.REMOVALS, MovieChanges.BOTH -> client.trackedMovieIds(creds)
                MovieChanges.STATUSES, MovieChanges.NONE -> null
            }
            if (membership != null && items.any { it.simklId !in membership }) {
                throw SimklUpstreamException("Inconsistent Simkl membership", retryable = true)
            }
            publisher.publish(
                accountId = accountId,
                generation = active.authorizationGeneration,
                current = current,
                activities = activities,
                items = items,
                membership = membership,
                changed = change != MovieChanges.NONE,
            )
        }
    }

    fun isFresh(checkedAt: OffsetDateTime?): Boolean =
        checkedAt != null && clock.instant().isBefore(checkedAt.toInstant().plus(settings.activitiesCheckInterval))
}

// ===== SimklWriteApi.kt =====
internal interface SimklWriteApi {
    @PostExchange("/sync/add-to-list")
    fun addToList(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @RequestBody
        request: SimklAddToListRequest,
    ): JsonNode?

    @PostExchange("/sync/history")
    fun addToHistory(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @RequestBody
        request: SimklHistoryRequest,
    ): JsonNode?

    @PostExchange("/sync/history/remove")
    fun removeFromHistory(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @RequestBody
        request: SimklHistoryRequest,
    ): JsonNode?

    @PostExchange("/scrobble/checkin")
    fun checkin(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @RequestBody
        request: SimklCheckinRequest,
    ): String?
}

@JsonInclude(JsonInclude.Include.NON_NULL)
internal data class SimklWriteIdsDto(
    val simkl: Long? = null,
    val imdb: String? = null,
    val tmdb: Long? = null,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
internal data class SimklAddToListRequest(val movies: List<EntryDto>) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    data class EntryDto(
        val to: String,
        val ids: SimklWriteIdsDto,
    )
}

@JsonInclude(JsonInclude.Include.NON_NULL)
internal data class SimklHistoryRequest(val movies: List<EntryDto>) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    data class EntryDto(
        val ids: SimklWriteIdsDto,
        @param:JsonProperty("watched_at")
        val watchedAt: String? = null,
    )
}

@JsonInclude(JsonInclude.Include.NON_NULL)
internal data class SimklCheckinRequest(val movie: MovieDto) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    data class MovieDto(val ids: SimklWriteIdsDto)
}

// ===== SimklWrites.kt =====
class SimklInsufficientScopeException : RuntimeException("Reconnect Simkl to enable writes")

data class SimklMovieIds(
    val simklId: Long? = null,
    val imdbId: String? = null,
    val tmdbId: Long? = null,
) {
    fun hasAny(): Boolean =
        (simklId != null && simklId > 0L) || !imdbId.isNullOrBlank() || (tmdbId != null && tmdbId > 0L)
}

private const val SIMKL_WRITE_RATE_LIMIT_MARKER = "RATE_LIMIT"
private const val PLAN_TO_WATCH_LIST = "plantowatch"

@Service
class SimklWrites internal constructor(
    private val syncApi: SimklWriteApi,
    private val settings: SimklProperties,
    private val clock: Clock,
) {
    private val writeLock = ReentrantLock()
    private var nextWriteAllowedAt: Instant = Instant.EPOCH

    fun addMovieToWatchlist(creds: SimklCredentials, ids: SimklMovieIds) {
        val dto = toWriteIds(ids)
        val movies = callAuthorizedWrite {
            syncApi.addToList(
                bearer(creds.accessToken),
                SimklAddToListRequest(movies = listOf(SimklAddToListRequest.EntryDto(PLAN_TO_WATCH_LIST, dto))),
            )
        }.confirmedMovies("added")
        val item = movies.takeIf { it.isArray }?.singleOrNull()
        if (item?.path("to")?.asString("") != PLAN_TO_WATCH_LIST) {
            throw SimklUpstreamException("Simkl did not confirm the planned movie")
        }
    }

    /** Marks a movie as watched in Simkl history (`POST /sync/history`). */
    fun markMovieWatched(creds: SimklCredentials, ids: SimklMovieIds, watchedAt: OffsetDateTime) {
        val dto = toWriteIds(ids)
        val formatted = DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(watchedAt)
        val movies = callAuthorizedWrite {
            syncApi.addToHistory(
                bearer(creds.accessToken),
                SimklHistoryRequest(movies = listOf(SimklHistoryRequest.EntryDto(dto, formatted))),
            )
        }.confirmedMovies("added")
        if (!movies.isIntegralNumber || movies.asLong() != 1L) {
            throw SimklUpstreamException("Simkl did not confirm the watched movie")
        }
    }

    /** Removes a movie from Simkl watchlist and watched history (`POST /sync/history/remove`). */
    fun removeMovieFromLists(creds: SimklCredentials, ids: SimklMovieIds) {
        val dto = toWriteIds(ids)
        val movies = callAuthorizedWrite {
            syncApi.removeFromHistory(
                bearer(creds.accessToken),
                SimklHistoryRequest(movies = listOf(SimklHistoryRequest.EntryDto(dto))),
            )
        }.confirmedMovies("deleted")
        if (!movies.isIntegralNumber || movies.asLong() !in 0L..1L) {
            throw SimklUpstreamException("Simkl did not confirm movie removal")
        }
    }

    /** Records an active movie check-in (`POST /scrobble/checkin`). */
    fun checkinMovie(creds: SimklCredentials, ids: SimklMovieIds) {
        val dto = toWriteIds(ids)
        callAuthorizedWrite {
            syncApi.checkin(
                bearer(creds.accessToken),
                SimklCheckinRequest(movie = SimklCheckinRequest.MovieDto(dto)),
            )
        }
    }

    private fun toWriteIds(ids: SimklMovieIds): SimklWriteIdsDto {
        require(ids.hasAny()) { "At least one external ID is required for Simkl writes" }
        return SimklWriteIdsDto(
            simkl = ids.simklId?.takeIf { it > 0L },
            imdb = ids.imdbId?.takeIf { it.isNotBlank() },
            tmdb = ids.tmdbId?.takeIf { it > 0L },
        )
    }

    // A 201 may include rejected input. Never publish a local change from an ambiguous response.
    private fun JsonNode?.confirmedMovies(operation: String): JsonNode {
        val rejected = this?.path("not_found")?.path("movies")
        if (rejected == null || !rejected.isArray || !rejected.isEmpty || has("error")) {
            throw SimklUpstreamException("Simkl did not accept the movie update")
        }
        return path(operation).path("movies")
    }

    private fun <T> callAuthorizedWrite(block: () -> T): T {
        awaitWriteSlot()
        try {
            return simklRequest(clock, block)
        } catch (_: HttpClientErrorException.Forbidden) {
            throw SimklInsufficientScopeException()
        } catch (ex: HttpClientErrorException) {
            if (ex.statusCode.value() == 400 &&
                ex.responseBodyAsString.contains(SIMKL_WRITE_RATE_LIMIT_MARKER, ignoreCase = true)
            ) {
                throw SimklRateLimitException("Simkl write rate limit reached", settings.writeLockoutDuration.seconds)
            }
            throw SimklUpstreamException("Simkl rejected the movie update")
        }
    }

    private fun awaitWriteSlot() {
        val waitMillis =
            writeLock.withLock {
                val current = clock.instant()
                val scheduled =
                    if (current.isBefore(nextWriteAllowedAt)) {
                        nextWriteAllowedAt
                    } else {
                        current
                    }
                nextWriteAllowedAt = scheduled.plus(settings.writeInterval)
                Duration.between(current, scheduled).toMillis().coerceAtLeast(0L)
            }
        if (waitMillis > 0L) {
            try {
                Thread.sleep(waitMillis)
            } catch (ex: InterruptedException) {
                Thread.currentThread().interrupt()
                throw SimklRateLimitException("Interrupted waiting for Simkl write budget")
            }
        }
    }

    private fun bearer(accessToken: String): String = "Bearer $accessToken"
}

// ===== SourceDetailsReader.kt =====

/** Only these fields can enter the identification tool response. */
class SourceEvidence(
    val filename: String,
    @get:JsonProperty("original_filename")
    val originalFilename: String?,
    val files: List<File>,
) {
    class File(
        val path: String,
        val bytes: Long,
    )
}

/** Evidence capability: fetches sanitized source metadata for media identification (no links or credentials). */
fun interface SourceDetailsReader {
    fun readDetails(connection: AuthorizedAccount, sourceId: String): SourceEvidence
}

/** Provider-specific implementation of [SourceDetailsReader], receiving an ownership- and generation-fenced connection. */
interface ProviderSourceDetailsReader {
    val provider: ServiceProvider

    fun readDetails(connection: LinkedAccount, sourceId: String): SourceEvidence
}

@Component
internal class RoutingSourceDetailsReader(
    private val connections: LinkedAccountRepository,
    readers: List<ProviderSourceDetailsReader>,
) : SourceDetailsReader {
    private val byProvider = indexByProvider(readers) { it.provider }

    override fun readDetails(connection: AuthorizedAccount, sourceId: String): SourceEvidence {
        val record = resolveConnection(connections, connection)
        val adapter = byProvider[record.provider] ?: throw ConnectionNotFoundException()
        return adapter.readDetails(record, sourceId)
    }
}

// ===== SyncCommands.kt =====
private val syncCommandsLogger = KotlinLogging.logger("vault.medialibrary.SyncCommands")

enum class SyncStartIssue { REAUTHORIZATION_REQUIRED, UNCONFIRMED }

data class SyncStartFailure(
    val connectionId: UUID,
    val reason: SyncStartIssue,
)

data class SyncSubmission(
    val items: List<Sync>,
    val failures: List<SyncStartFailure>,
)

@Service
internal class SyncCommands(
    private val client: WorkflowClient,
    private val inventory: InventoryScanRepository,
    private val settings: SyncProperties,
    private val queries: SyncQueries,
    private val clock: Clock,
) {
    fun start(userId: UUID, connectionIds: Set<UUID>): SyncSubmission {
        // Resolve ownership of the entire selection before issuing any side effects.
        val targets = inventory.scanTargets(userId, connectionIds)
        val accepted = mutableListOf<Sync>()
        val failures = mutableListOf<SyncStartFailure>()
        for (target in targets) {
            val id = target.connectionId
            if (target.requiresReauthorization) {
                failures.add(SyncStartFailure(id, SyncStartIssue.REAUTHORIZATION_REQUIRED))
                continue
            }
            try {
                accepted.add(submit(userId, id))
            } catch (error: RuntimeException) {
                if (error !is WorkflowServiceException && error !is StatusRuntimeException) {
                    throw error
                }
                // A lost response does not prove that the server rejected the signal.
                syncCommandsLogger.warn { "Sync submission unconfirmed for $id (${error.javaClass.simpleName})" }
                failures.add(SyncStartFailure(id, SyncStartIssue.UNCONFIRMED))
            }
        }
        return SyncSubmission(accepted, failures)
    }

    private fun submit(userId: UUID, connectionId: UUID): Sync {
        val command = ConnectionSyncCommand(userId, connectionId, settings.identificationTaskQueue)
        val workflow =
            client.newWorkflowStub(
                ConnectionSyncWorkflow::class.java,
                syncWorkflowOptions(userId, connectionId, settings.taskQueue),
            )
        val batch = client.newSignalWithStartRequest()
        batch.add(workflow::sync, command)
        batch.add(workflow::requestResync)
        val execution = client.signalWithStart(batch)
        syncCommandsLogger.atInfo {
            message = "Connection sync accepted by Temporal"
            payload =
                mapOf(
                    "workflowId" to execution.workflowId,
                    "runId" to execution.runId,
                    "connectionId" to connectionId,
                )
        }
        return Sync(
            id = UUID.fromString(execution.runId),
            connectionId = connectionId,
            status = SyncState.RUNNING,
            startedAt = clock.instant(),
            finishedAt = null,
            result = null,
        )
    }

    fun cancel(userId: UUID, connectionId: UUID, id: UUID): Sync {
        val run = queries.ownedRun(userId, connectionId, id)
        run.cancel()
        return queries.describe(run, connectionId)
    }
}

// ===== SyncController.kt =====
private const val SYNC_CONTROLLER_MAX_CURSOR_LENGTH = 512
private const val SYNC_CONTROLLER_DEFAULT_PAGE_LIMIT = "20"
private const val SYNC_CONTROLLER_MAX_PAGE_LIMIT = 50L

@RestController
@RequestMapping(SyncController.PATH, produces = [SpringMediaType.APPLICATION_JSON_VALUE])
internal class SyncController(
    private val commands: SyncCommands,
    private val queries: SyncQueries,
) {
    @PostMapping(consumes = [SpringMediaType.APPLICATION_JSON_VALUE])
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun createSync(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @Valid
        @RequestBody
        request: CreateSyncRequest,
    ): SyncSubmission = commands.start(principal.userId, request.connectionIds)

    @GetMapping
    fun listSyncs(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @RequestParam(required = false)
        connectionId: UUID?,
        @RequestParam(required = false)
        status: SyncState?,
        @RequestParam(required = false)
        @Size(max = SYNC_CONTROLLER_MAX_CURSOR_LENGTH)
        cursor: String?,
        @RequestParam(defaultValue = SYNC_CONTROLLER_DEFAULT_PAGE_LIMIT)
        @Min(1)
        @Max(SYNC_CONTROLLER_MAX_PAGE_LIMIT)
        limit: Int,
    ): CursorPage<Sync> = queries.list(principal.userId, connectionId, status, limit, cursor)

    @GetMapping("/{id}")
    fun getSync(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @RequestParam
        connectionId: UUID,
        @PathVariable
        id: UUID,
    ): Sync = queries.get(principal.userId, connectionId, id)

    @PostMapping("/{id}/cancel")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun cancelSync(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @RequestParam
        connectionId: UUID,
        @PathVariable
        id: UUID,
    ): Sync = commands.cancel(principal.userId, connectionId, id)

    companion object {
        const val PATH = "/api/syncs"
    }
}

// ===== SyncExceptionHandler.kt =====
private const val PROBLEM_TEMPORAL_UNAVAILABLE = "temporal-unavailable"
private const val PROBLEM_SYNC_NOT_FOUND = "sync-not-found"
private const val PROBLEM_SYNC_ERROR = "sync-error"
private const val PROBLEM_SYNC_UNCONFIRMED = "sync-operation-unconfirmed"
private val UNAVAILABLE_GRPC_CODES =
    setOf(
        Status.Code.UNAVAILABLE,
        Status.Code.DEADLINE_EXCEEDED,
        Status.Code.RESOURCE_EXHAUSTED,
        Status.Code.CANCELLED,
        Status.Code.UNKNOWN,
        Status.Code.NOT_FOUND,
    )

@RestControllerAdvice(assignableTypes = [SyncController::class])
internal class SyncExceptionHandler {
    @ExceptionHandler(WorkflowNotFoundException::class)
    fun missing(error: WorkflowNotFoundException): ProblemDetail {
        val rpc = error.cause as? StatusRuntimeException
        if (rpc != null && StatusUtils.hasFailure(rpc, NamespaceNotFoundFailure::class.java)) {
            return apiProblem(
                HttpStatus.SERVICE_UNAVAILABLE,
                PROBLEM_TEMPORAL_UNAVAILABLE,
                "The Temporal namespace is unavailable",
            )
        }
        return apiProblem(HttpStatus.NOT_FOUND, PROBLEM_SYNC_NOT_FOUND, "No retained sync execution was found")
    }

    @ExceptionHandler(TimeoutException::class)
    fun timeout(): ProblemDetail = apiProblem(
        HttpStatus.SERVICE_UNAVAILABLE,
        PROBLEM_TEMPORAL_UNAVAILABLE,
        "The sync result is temporarily unavailable",
    )

    @ExceptionHandler(WorkflowServiceException::class, StatusRuntimeException::class)
    fun failure(error: RuntimeException, method: HttpMethod): ProblemDetail {
        val rpc = error as? StatusRuntimeException ?: error.cause as? StatusRuntimeException
        val unavailable = rpc != null && rpc.status.code in UNAVAILABLE_GRPC_CODES
        if (!unavailable) {
            return apiProblem(HttpStatus.INTERNAL_SERVER_ERROR, PROBLEM_SYNC_ERROR, "Sync operation failed")
        }
        return if (method == HttpMethod.POST) {
            apiProblem(
                HttpStatus.SERVICE_UNAVAILABLE,
                PROBLEM_SYNC_UNCONFIRMED,
                "Temporal could not confirm the operation; inspect ${SyncController.PATH} before retrying",
            )
        } else {
            apiProblem(
                HttpStatus.SERVICE_UNAVAILABLE,
                PROBLEM_TEMPORAL_UNAVAILABLE,
                "Temporal is temporarily unavailable",
            )
        }
    }
}

// ===== SyncExecutionMapper.kt =====
@Component
internal class SyncExecutionMapper(
    private val client: WorkflowClient,
    private val clock: Clock,
) {
    fun toSync(info: WorkflowExecutionInfo, connectionId: UUID): Sync {
        val state = state(info.status)
        return Sync(
            id = UUID.fromString(info.execution.runId),
            connectionId = connectionId,
            status = state,
            startedAt =
            if (info.hasStartTime()) {
                toInstant(info.startTime)
            } else {
                clock.instant()
            },
            finishedAt =
            if (info.hasCloseTime()) {
                toInstant(info.closeTime)
            } else {
                null
            },
            result = readResult(info.memo),
        )
    }

    private fun readResult(memo: Memo): SyncResult? {
        val payload = memo.fieldsMap[SYNC_MEMO_RESULT] ?: return null
        return client.options.dataConverter.fromPayload(
            payload,
            SyncResult::class.java,
            SyncResult::class.java,
        )
    }

    private fun toInstant(timestamp: Timestamp): Instant =
        Instant.ofEpochSecond(timestamp.seconds, timestamp.nanos.toLong())

    private fun state(status: WorkflowExecutionStatus): SyncState = when (status) {
        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_RUNNING,
        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_CONTINUED_AS_NEW,
        -> SyncState.RUNNING

        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_PAUSED -> SyncState.PAUSED

        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED -> SyncState.COMPLETED

        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_FAILED -> SyncState.FAILED

        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_CANCELED -> SyncState.CANCELED

        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_TERMINATED -> SyncState.TERMINATED

        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_TIMED_OUT -> SyncState.TIMED_OUT

        else -> throw IllegalStateException("Unsupported Temporal workflow status")
    }
}

// ===== SyncModels.kt =====
internal const val SYNC_MEMO_RESULT = "result"

data class CreateSyncRequest(
    @get:Size(min = 1, max = 100)
    val connectionIds: Set<@NotNull UUID>,
)

/** Public sync lifecycle; independent of Temporal's wire enum. */
enum class SyncState(internal val visibilityValue: String) {
    RUNNING("Running"),
    PAUSED("Paused"),
    COMPLETED("Completed"),
    FAILED("Failed"),
    CANCELED("Canceled"),
    TERMINATED("Terminated"),
    TIMED_OUT("TimedOut"),
}

// Execution state describes orchestration, not whether every entry was identified.
data class Sync(
    val id: UUID,
    val connectionId: UUID,
    val status: SyncState,
    val startedAt: Instant,
    val finishedAt: Instant?,
    val result: SyncResult?,
)

// ===== SyncProperties.kt =====
@ConfigurationProperties("app.sync")
class SyncProperties(
    val taskQueue: String,
    val identificationTaskQueue: String = "identification",
    val connectorMaxConcurrentActivities: Int = 8,
    val connectorActivitiesPerSecond: Double = 5.0,
    val identificationMaxConcurrentActivities: Int = 16,
    val identificationActivitiesPerSecond: Double = 20.0,
    val cleanupInterval: Duration = Duration.ofDays(30),
    val staleEntryCleanupInterval: Duration = Duration.ofDays(1),
    val cleanupJitter: Duration = Duration.ofSeconds(15),
    val deploymentName: String = "",
    val buildId: String = "",
    val resultTimeout: Duration = Duration.ofSeconds(5),
) {
    init {
        require(deploymentName.isBlank() == buildId.isBlank()) {
            "Set both app.sync.deployment-name and app.sync.build-id for worker versioning, or leave both blank"
        }

        require(taskQueue.isNotBlank()) { "app.sync.task-queue must be nonblank" }
        require(identificationTaskQueue.isNotBlank()) { "app.sync.identification-task-queue must be nonblank" }
        require(connectorMaxConcurrentActivities in 1..64) {
            "app.sync.connector-max-concurrent-activities must be in 1..64"
        }
        require(connectorActivitiesPerSecond >= 0.1) {
            "app.sync.connector-activities-per-second must be at least 0.1"
        }
        require(identificationMaxConcurrentActivities in 1..64) {
            "app.sync.identification-max-concurrent-activities must be in 1..64"
        }
        require(identificationActivitiesPerSecond >= 0.1) {
            "app.sync.identification-activities-per-second must be at least 0.1"
        }
        require(cleanupInterval >= Duration.ofSeconds(30)) { "app.sync.cleanup-interval must be at least 30s" }
        require(staleEntryCleanupInterval >= Duration.ofSeconds(30)) {
            "app.sync.stale-entry-cleanup-interval must be at least 30s"
        }
        require(!cleanupJitter.isNegative && cleanupJitter < cleanupInterval) {
            "app.sync.cleanup-jitter must be non-negative and less than cleanup-interval"
        }
        require(resultTimeout >= Duration.ofSeconds(1)) { "app.sync.result-timeout must be at least 1s" }
    }
}

// ===== SyncQueries.kt =====
private val CURSOR_ENCODER = Base64.getUrlEncoder().withoutPadding()
private val CURSOR_DECODER = Base64.getUrlDecoder()

class InvalidSyncCursorException : RuntimeException("Invalid sync pagination cursor")

@Service
internal class SyncQueries(
    private val client: WorkflowClient,
    private val connections: LinkedAccountRepository,
    private val settings: SyncProperties,
    private val mapper: SyncExecutionMapper,
) {
    fun list(userId: UUID, connectionId: UUID?, status: SyncState?, limit: Int, cursor: String?): CursorPage<Sync> {
        val targetConnectionIds =
            if (connectionId == null) {
                connections.ownedIds(userId)
            } else {
                connections.requireOwned(userId, connectionId)
                listOf(connectionId)
            }
        if (targetConnectionIds.isEmpty()) {
            return CursorPage()
        }
        val accountsByWorkflow = targetConnectionIds.associateBy { connectionSyncWorkflowId(userId, it) }
        val query = buildVisibilityQuery(accountsByWorkflow.keys, status)
        val request =
            ListWorkflowExecutionsRequest
                .newBuilder()
                .setNamespace(client.options.namespace)
                .setQuery(query)
                .setPageSize(limit)
                .apply {
                    if (!cursor.isNullOrBlank()) {
                        setNextPageToken(decodeCursor(cursor))
                    }
                }.build()
        val response = client.workflowServiceStubs.blockingStub().listWorkflowExecutions(request)
        // The visibility token advances past exactly these rows. Current runs are read by ID.
        val items = response.executionsList.map { info ->
            // A workflow memo is user-defined metadata. Only the owned workflow IDs establish membership.
            val account = accountsByWorkflow[info.execution.workflowId] ?: throw InvalidSyncCursorException()
            mapper.toSync(info, account)
        }
        val nextCursor =
            if (!response.nextPageToken.isEmpty) {
                CURSOR_ENCODER.encodeToString(response.nextPageToken.toByteArray())
            } else {
                null
            }
        return CursorPage(items = items, nextCursor = nextCursor)
    }

    fun get(userId: UUID, connectionId: UUID, id: UUID): Sync =
        describe(ownedRun(userId, connectionId, id), connectionId)

    fun ownedRun(userId: UUID, connectionId: UUID, id: UUID): WorkflowStub {
        connections.requireOwned(userId, connectionId)
        val workflowId = connectionSyncWorkflowId(userId, connectionId)
        return client.newUntypedWorkflowStub(workflowTarget(workflowId, id.toString()))
    }

    fun describe(run: WorkflowStub, connectionId: UUID): Sync {
        val sync = mapper.toSync(run.describe().rawDescription.workflowExecutionInfo, connectionId)
        if (sync.status != SyncState.COMPLETED || sync.result != null) {
            return sync
        }
        val result = run.getResult(settings.resultTimeout.toMillis(), TimeUnit.MILLISECONDS, SyncResult::class.java)
        return sync.copy(result = result)
    }

    private fun buildVisibilityQuery(workflowIds: Set<String>, status: SyncState?): String {
        val owned = workflowIds.joinToString(" OR ", "(", ")") { "WorkflowId = '$it'" }
        return status?.let { "$owned AND ExecutionStatus = '${it.visibilityValue}'" } ?: owned
    }

    private fun decodeCursor(cursor: String): ByteString = try {
        ByteString.copyFrom(CURSOR_DECODER.decode(cursor))
    } catch (_: IllegalArgumentException) {
        throw InvalidSyncCursorException()
    }
}

// ===== SyncResult.kt =====

/** Processing outcomes summed across completed passes. A retried entry may contribute to multiple passes. */
data class SyncResult
@JsonCreator
constructor(
    @param:JsonProperty("identified")
    val identified: Long = 0,
    @param:JsonProperty("unresolved")
    val unresolved: Long = 0,
    @param:JsonProperty("failed")
    val failed: Long = 0,
    @param:JsonProperty("skipped")
    val skipped: Long = 0,
    @param:JsonProperty("removed")
    val removed: Long = 0,
) {
    fun record(outcome: IdentificationOutcome): SyncResult = when (outcome) {
        IdentificationOutcome.IDENTIFIED -> copy(identified = identified + 1)
        IdentificationOutcome.UNRESOLVED -> copy(unresolved = unresolved + 1)
        IdentificationOutcome.FAILED -> copy(failed = failed + 1)
        IdentificationOutcome.SKIPPED -> copy(skipped = skipped + 1)
    }

    operator fun plus(other: SyncResult): SyncResult = SyncResult(
        identified + other.identified,
        unresolved + other.unresolved,
        failed + other.failed,
        skipped + other.skipped,
        removed + other.removed,
    )
}

// ===== TemporalBuildIdentityConfiguration.kt =====
private const val SHORT_SHA_LENGTH = 7

/**
 * Surfaces the Git build SHA in Temporal client and worker identity (visible in Temporal UI)
 * without enabling worker deployment versioning.
 */
@Configuration(proxyBeanMethods = false)
internal class TemporalBuildIdentityConfiguration {
    @Bean
    fun buildIdentityCustomizer(
        @Value("\${spring.application.name:media-library}") appName: String,
        build: BuildMetadata,
    ): TemporalOptionsCustomizer<WorkflowClientOptions.Builder> {
        val shortSha = build.commit.take(SHORT_SHA_LENGTH)
        val host =
            runCatching { InetAddress.getLocalHost().hostName }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: "unknown"
        val identity = "$appName-$shortSha@$host"
        return TemporalOptionsCustomizer { builder ->
            builder.setIdentity(identity)
        }
    }
}

// ===== TemporalWorkerVersioningConfiguration.kt =====
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = ["spring.temporal.start-workers"], havingValue = "true", matchIfMissing = true)
internal class TemporalWorkerVersioningConfiguration {
    @Bean
    fun workerDeploymentVersioningCustomizer(
        settings: SyncProperties,
    ): TemporalOptionsCustomizer<WorkerOptions.Builder> = TemporalOptionsCustomizer { builder ->
        if (settings.deploymentName.isNotBlank()) {
            builder.setDeploymentOptions(
                WorkerDeploymentOptions
                    .newBuilder()
                    .setUseVersioning(true)
                    .setVersion(WorkerDeploymentVersion(settings.deploymentName, settings.buildId))
                    .setDefaultVersioningBehavior(VersioningBehavior.PINNED)
                    .build(),
            )
        }
        builder
    }
}

// ===== TmdbClient.kt =====
internal class TmdbInvalidResponseException : RuntimeException("TMDB returned an invalid response")

@Component
class TmdbClient(
    builder: RestClient.Builder,
    private val settings: TmdbProperties,
) {
    private val http = builder.clone().build()
    private val images = TmdbImages(settings.imageBaseUrl, settings.backdropSize)

    fun searchMovies(query: String, page: Int? = null, year: String? = null): JsonNode =
        search("movie", query, page, year)

    fun searchTv(query: String, page: Int? = null): JsonNode = search("tv", query, page)

    fun searchMulti(query: String, page: Int? = null): JsonNode = search("multi", query, page)

    private fun search(kind: String, query: String, page: Int?, year: String? = null): JsonNode {
        val response = get("search/$kind", "query" to query, "page" to page, "year" to year)
        val results = response.path("results")
        if (!results.isArray || results.any { it.positiveId() == null }) {
            throw TmdbInvalidResponseException()
        }
        return response
    }

    fun movieEvidence(id: Long): JsonNode = details(id, "release_dates,alternative_titles,credits")

    fun movie(id: Long): TmdbMovie = details(id, "videos,images", "en,null").toMovie(id, images)

    fun movieCast(tmdbId: Long, limit: Int): List<CastMember> {
        if (tmdbId <= 0L || limit <= 0) {
            return emptyList()
        }
        val credits = get("movie/$tmdbId/credits")
        val cast = credits.path("cast")
        if (!cast.isArray) {
            return emptyList()
        }
        val profileBase = settings.imageBaseUrl.toString().trimEnd('/') + "/w300"
        return cast
            .mapNotNull { member ->
                if (!member.isObject) {
                    return@mapNotNull null
                }
                val id = member.path("id").asLong(0L)
                val name = member.textOrNull("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                if (id <= 0L) {
                    return@mapNotNull null
                }
                val character = member.textOrNull("character")?.takeIf { it.isNotBlank() }
                val profilePath =
                    member.textOrNull("profile_path")?.takeIf { it.startsWith("/") && !it.startsWith("//") }
                CastMember(
                    id = id,
                    name = name,
                    character = character,
                    profileUrl = profilePath?.let { "$profileBase$it" },
                )
            }.take(limit)
    }

    private fun details(id: Long, append: String, imageLanguages: String? = null): JsonNode {
        require(id > 0)
        val response = get("movie/$id", "append_to_response" to append, "include_image_language" to imageLanguages)
        if (response.positiveId() != id || response.textOrNull("title") == null) {
            throw TmdbInvalidResponseException()
        }
        return response
    }

    private fun get(path: String, vararg parameters: Pair<String, Any?>): JsonNode {
        // Treat braces and reserved characters in titles as data, never as URI templates.
        val uri = UriComponentsBuilder.fromUri(settings.baseUrl).path(path).queryParam("api_key", "{api_key}")
        val values = mutableMapOf<String, Any>("api_key" to settings.apiKey)
        for ((name, value) in parameters) {
            if (value != null) {
                uri.queryParam(name, "{$name}")
                values[name] = value
            }
        }
        return http
            .get()
            .uri(uri.encode().buildAndExpand(values).toUri())
            .retrieve()
            .body<JsonNode>()
            ?.takeIf { it.isObject } ?: throw TmdbInvalidResponseException()
    }
}

private fun JsonNode.positiveId(): Long? =
    path("id").takeIf { it.isIntegralNumber && it.canConvertToLong() }?.asLong()?.takeIf { it > 0 }

internal fun JsonNode.textOrNull(name: String): String? = path(name)
    .takeIf { it.isString }
    ?.asString()
    ?.trim()
    ?.takeIf { it.isNotEmpty() }

// ===== TmdbImages.kt =====
private val imagePath = Regex("/[A-Za-z0-9_-]+[.][A-Za-z0-9]+")

internal class TmdbImages(
    baseUrl: URI,
    private val backdropSize: String,
) {
    private val base = baseUrl.toString().trimEnd('/')

    fun poster(movie: JsonNode): String? = movie.image("poster_path")?.let { "$base/w500$it" }

    fun backdrop(movie: JsonNode): String? {
        val candidates = movie
            .path("images")
            .path("backdrops")
            .takeIf { it.isArray }
            ?.filter { it.image("file_path") != null }
            .orEmpty()
        val priority =
            compareBy<JsonNode>({
                it.path("vote_count").asInt(0)
            }, { it.path("vote_average").asDouble(0.0) }, { it.image("file_path") })
        val path = candidates.filter { it.textOrNull("iso_639_1") == "en" }.maxWithOrNull(priority)?.image("file_path")
            ?: candidates.filter { it.path("iso_639_1").isNull }.maxWithOrNull(priority)?.image("file_path")
            ?: movie.image("backdrop_path")
            ?: candidates.maxWithOrNull(priority)?.image("file_path")
        return path?.let { "$base/$backdropSize$it" }
    }

    private fun JsonNode.image(name: String): String? = textOrNull(name)?.takeIf { it.matches(imagePath) }
}

// ===== TmdbMovie.kt =====
data class TmdbMovie(
    val tmdbId: Long,
    val title: String,
    val imdbId: String? = null,
    val releasedDate: LocalDate? = null,
    val runtimeMinutes: Int? = null,
    val genres: List<String> = emptyList(),
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val youtubeTrailerKey: String? = null,
) {
    init {
        require(tmdbId > 0)
        require(title.isNotBlank())
    }
}

internal fun JsonNode.toMovie(id: Long, images: TmdbImages): TmdbMovie = TmdbMovie(
    tmdbId = id,
    title = textOrNull("title") ?: throw TmdbInvalidResponseException(),
    imdbId = textOrNull("imdb_id"),
    releasedDate = try {
        textOrNull("release_date")?.let(LocalDate::parse)
    } catch (_: DateTimeParseException) {
        null
    },
    runtimeMinutes = path("runtime").takeIf { it.isIntegralNumber && it.canConvertToInt() }?.asInt()?.takeIf { it > 0 },
    genres = path("genres")
        .takeIf { it.isArray }
        ?.mapNotNull { it.textOrNull("name") }
        ?.distinct()
        .orEmpty(),
    posterUrl = images.poster(this),
    backdropUrl = images.backdrop(this),
    youtubeTrailerKey = selectTrailer(path("videos").path("results")),
)

private val videoKey = Regex("[a-zA-Z0-9_-]+")

internal fun selectTrailer(videos: JsonNode): String? = videos
    .takeIf { it.isArray }
    ?.filter {
        it.textOrNull("site") == "YouTube" && it.textOrNull("type") == "Trailer" &&
            it.textOrNull("key")?.matches(videoKey) == true
    }?.maxWithOrNull(
        compareBy({
            it.path("official").asBoolean(false)
        }, { it.textOrNull("iso_639_1") == "en" }, { it.textOrNull("key") }),
    )?.textOrNull("key")

// ===== TmdbProperties.kt =====
@ConfigurationProperties("app.tmdb")
class TmdbProperties(
    val baseUrl: URI,
    val apiKey: String,
    val imageBaseUrl: URI = URI("https://image.tmdb.org/t/p/"),
    val backdropSize: String = "w1280",
) {
    init {
        require(apiKey.isNotBlank()) { "app.tmdb.api-key must be configured" }
        requireHttpBaseUri(baseUrl, "app.tmdb.base-url")
        requireHttpBaseUri(imageBaseUrl, "app.tmdb.image-base-url")
        require(backdropSize.matches(Regex("w[1-9][0-9]*|original"))) {
            "app.tmdb.backdrop-size must be a TMDB width or original"
        }
    }
}

// ===== TmdbResponseProjector.kt =====
private const val MAX_SEARCH_OVERVIEW_CHARS = 180
private const val MAX_DETAIL_OVERVIEW_CHARS = 300
private const val MAX_TOP_CAST = 6
private const val MAX_WRITERS = 3
private const val MAX_ALT_TITLES = 12
private val WRITER_JOBS = setOf("Writer", "Screenplay")

/**
 * Projects raw TMDB search and detail payloads into compact JSON containing only the fields
 * needed for media identification (directors, top cast, release years, alt titles, short overview).
 *
 * Cuts typical `tmdb_movie_details` payloads from 10k-25k tokens down to ~250-400 tokens.
 */
internal object TmdbResponseProjector {
    fun projectSearch(mapper: JsonMapper, raw: JsonNode): JsonNode {
        val out = linkedMapOf<String, Any?>()
        val page = raw.path("page").takeIf { it.isIntegralNumber }?.asInt()
        val totalPages = raw.path("total_pages").takeIf { it.isIntegralNumber }?.asInt()
        if (totalPages != null && totalPages > 1) {
            if (page != null) {
                out["page"] = page
            }
            out["total_pages"] = totalPages
        }
        if (raw.path("total_results").isIntegralNumber) {
            out["total_results"] = raw.path("total_results").asInt()
        }
        val results =
            raw
                .path("results")
                .toList()
                .map { item ->
                    projectSearchItem(item)
                }
        out["results"] = results
        return mapper.valueToTree(out)
    }

    fun projectMovieDetails(mapper: JsonMapper, raw: JsonNode): JsonNode {
        val out = linkedMapOf<String, Any?>()
        putIfPositiveLong(out, "id", raw.path("id"))
        putIfNonBlank(out, "imdb_id", raw.path("imdb_id"))
        val title = raw.path("title").optionalText()
        if (title != null) {
            out["title"] = title
        }
        val originalTitle = raw.path("original_title").optionalText()
        if (originalTitle != null && originalTitle != title) {
            out["original_title"] = originalTitle
        }
        putIfNonBlank(out, "original_language", raw.path("original_language"))
        putIfNonBlank(out, "release_date", raw.path("release_date"))
        if (raw.path("runtime").isIntegralNumber && raw.path("runtime").asInt() > 0) {
            out["runtime"] = raw.path("runtime").asInt()
        }
        putIfNonBlank(out, "status", raw.path("status"))
        putIfNonBlank(out, "tagline", raw.path("tagline"))
        raw.path("overview").optionalText()?.let { overview ->
            out["overview"] = truncate(overview, MAX_DETAIL_OVERVIEW_CHARS)
        }
        val genres =
            raw
                .path("genres")
                .toList()
                .mapNotNull { it.path("name").optionalText() }
                .distinct()
        if (genres.isNotEmpty()) {
            out["genres"] = genres
        }
        val countries =
            raw
                .path("production_countries")
                .toList()
                .mapNotNull { it.path("iso_3166_1").optionalText() }
                .distinct()
        if (countries.isNotEmpty()) {
            out["production_countries"] = countries
        }
        val credits = raw.path("credits")
        if (credits.isObject) {
            val directors =
                credits
                    .path("crew")
                    .toList()
                    .filter { it.path("job").optionalText() == "Director" }
                    .mapNotNull { it.path("name").optionalText() }
                    .distinct()
            if (directors.isNotEmpty()) {
                out["directors"] = directors
            }
            val writers =
                credits
                    .path("crew")
                    .toList()
                    .filter { it.path("job").optionalText() in WRITER_JOBS }
                    .mapNotNull { it.path("name").optionalText() }
                    .distinct()
                    .take(MAX_WRITERS)
            if (writers.isNotEmpty()) {
                out["writers"] = writers
            }
            val cast =
                credits
                    .path("cast")
                    .toList()
                    .mapNotNull { it.path("name").optionalText() }
                    .distinct()
                    .take(MAX_TOP_CAST)
            if (cast.isNotEmpty()) {
                out["top_cast"] = cast
            }
        }
        val altTitles =
            raw
                .path("alternative_titles")
                .path("titles")
                .toList()
                .mapNotNull { it.path("title").optionalText() }
                .filter { it != title && it != originalTitle }
                .distinct()
                .take(MAX_ALT_TITLES)
        if (altTitles.isNotEmpty()) {
            out["alternative_titles"] = altTitles
        }
        val releaseYears =
            raw
                .path("release_dates")
                .path("results")
                .toList()
                .flatMap { country -> country.path("release_dates").toList() }
                .mapNotNull { entry ->
                    entry
                        .path("release_date")
                        .optionalText()
                        ?.take(4)
                        ?.toIntOrNull()
                }.distinct()
                .sorted()
        if (releaseYears.isNotEmpty()) {
            out["release_years"] = releaseYears
        }
        return mapper.valueToTree(out)
    }

    private fun projectSearchItem(item: JsonNode): Map<String, Any?> {
        val projected = linkedMapOf<String, Any?>()
        putIfPositiveLong(projected, "id", item.path("id"))
        putIfNonBlank(projected, "media_type", item.path("media_type"))
        val title = item.path("title").optionalText()
        val name = item.path("name").optionalText()
        if (title != null) {
            projected["title"] = title
        } else if (name != null) {
            projected["name"] = name
        }
        val originalTitle = item.path("original_title").optionalText()
        if (originalTitle != null && originalTitle != title) {
            projected["original_title"] = originalTitle
        }
        val originalName = item.path("original_name").optionalText()
        if (originalName != null && originalName != name) {
            projected["original_name"] = originalName
        }
        putIfNonBlank(projected, "original_language", item.path("original_language"))
        putIfNonBlank(projected, "release_date", item.path("release_date"))
        putIfNonBlank(projected, "first_air_date", item.path("first_air_date"))
        if (item.path("popularity").isNumber) {
            projected["popularity"] = (item.path("popularity").asDouble() * 10.0).roundToInt() / 10.0
        }
        item.path("overview").optionalText()?.let { overview ->
            projected["overview"] = truncate(overview, MAX_SEARCH_OVERVIEW_CHARS)
        }
        return projected
    }

    private fun putIfPositiveLong(target: MutableMap<String, Any?>, key: String, node: JsonNode) {
        if (node.isIntegralNumber && node.asLong() > 0) {
            target[key] = node.asLong()
        }
    }

    private fun putIfNonBlank(target: MutableMap<String, Any?>, key: String, node: JsonNode) {
        node.optionalText()?.let { value ->
            target[key] = value
        }
    }

    private fun JsonNode.optionalText(): String? =
        takeIf { it.isString }?.asString()?.trim()?.takeIf { it.isNotEmpty() }

    private fun truncate(text: String, maxChars: Int): String = if (text.length <= maxChars) {
        text
    } else {
        text.take(maxChars - 1).trimEnd() + "…"
    }
}

// ===== UpstreamServiceException.kt =====

/** Only expose public-safe details. Retrying an upstream operation requires an explicit opt-in. */
open class UpstreamServiceException(
    message: String,
    val retryable: Boolean = false,
) : RuntimeException(message)

// ===== UserRepository.kt =====
@Repository
class UserRepository(private val dsl: DSLContext) {
    @Transactional
    fun recordSignIn(identity: LoginIdentity, email: String, displayName: String?): AppUser {
        val existing = dsl
            .select(APP_USER.ID, APP_USER.EMAIL, APP_USER.DISPLAY_NAME, LOGIN_IDENTITY.EMAIL)
            .from(LOGIN_IDENTITY)
            .join(APP_USER)
            .on(APP_USER.ID.eq(LOGIN_IDENTITY.USER_ID))
            .where(LOGIN_IDENTITY.ISSUER.eq(identity.issuer))
            .and(LOGIN_IDENTITY.SUBJECT.eq(identity.subject))
            .fetchOne()

        val currentId = existing?.get(APP_USER.ID)
        if (existing != null && existing[LOGIN_IDENTITY.EMAIL] == email &&
            existing[APP_USER.EMAIL] == email && existing[APP_USER.DISPLAY_NAME] == displayName
        ) {
            return AppUser(requireNotNull(currentId), email, displayName)
        }

        val candidate = currentId ?: createUser(email, displayName)
        val owner = claimIdentity(identity, candidate, email)
        if (currentId == null) {
            if (owner == candidate) {
                return AppUser(owner, email, displayName)
            }
            // Another first sign-in won the unique (issuer, subject) constraint.
            dsl.deleteFrom(APP_USER).where(APP_USER.ID.eq(candidate)).execute()
        }

        dsl
            .update(APP_USER)
            .set(APP_USER.EMAIL, email)
            .set(APP_USER.DISPLAY_NAME, displayName)
            .where(APP_USER.ID.eq(owner))
            .execute()
        return AppUser(owner, email, displayName)
    }

    private fun createUser(email: String, displayName: String?): UUID = dsl
        .insertInto(APP_USER)
        .set(APP_USER.EMAIL, email)
        .set(APP_USER.DISPLAY_NAME, displayName)
        .returningResult(APP_USER.ID)
        .fetchSingle { requireNotNull(it.value1()) }

    private fun claimIdentity(identity: LoginIdentity, candidate: UUID, email: String): UUID = dsl
        .insertInto(LOGIN_IDENTITY)
        .set(LOGIN_IDENTITY.USER_ID, candidate)
        .set(LOGIN_IDENTITY.ISSUER, identity.issuer)
        .set(LOGIN_IDENTITY.SUBJECT, identity.subject)
        .set(LOGIN_IDENTITY.EMAIL, email)
        .onConflict(LOGIN_IDENTITY.ISSUER, LOGIN_IDENTITY.SUBJECT)
        .doUpdate()
        .set(LOGIN_IDENTITY.EMAIL, email)
        .returningResult(LOGIN_IDENTITY.USER_ID)
        .fetchSingle { requireNotNull(it.value1()) }

    fun find(id: UUID): AppUser? = dsl
        .select(APP_USER.ID, APP_USER.EMAIL, APP_USER.DISPLAY_NAME)
        .from(APP_USER)
        .where(APP_USER.ID.eq(id))
        .fetchOne { row ->
            AppUser(
                id = requireNotNull(row[APP_USER.ID]),
                email = requireNotNull(row[APP_USER.EMAIL]),
                displayName = row[APP_USER.DISPLAY_NAME],
            )
        }
}

// ===== VideoSelection.kt =====
@Component
class VideoSelection(settings: PlaybackProperties) {
    private val suffixes = settings.videoSuffixes

    /** Preserve provider order on ties. An index keeps the original file-to-link pairing intact. */
    fun <T> largestIndex(files: List<T>, path: (T) -> String, bytes: (T) -> Long): Int = files.indices
        .asSequence()
        .filter { index -> isVideo(path(files[index])) }
        .maxByOrNull { bytes(files[it]) }
        ?: throw PlaybackUnavailableException("No supported video was found in this copy")

    private fun isVideo(path: String): Boolean = suffixes.any { path.endsWith(it, ignoreCase = true) }
}

// ===== VisibleCopies.kt =====
// Inventory accounts keep their sync row and last publication while waiting for reauthorization.
internal fun DSLContext.visibleCopies(userId: UUID, accountIds: Set<UUID> = emptySet()) = run {
    val owned = LINKED_ACCOUNT.USER_ID.eq(userId)
    val accounts = LINKED_ACCOUNT.join(INVENTORY_SYNC).on(INVENTORY_SYNC.ACCOUNT_ID.eq(LINKED_ACCOUNT.ID))
    val selected = if (accountIds.isEmpty()) {
        DSL.noCondition()
    } else {
        val condition = LINKED_ACCOUNT.ID.`in`(accountIds)
        if (fetchCount(selectOne().from(accounts).where(owned.and(condition))) != accountIds.size) {
            throw InventoryAccountNotFoundException()
        }
        condition
    }
    identifiedCopies(userId).and(selected)
}

// ===== WatchStatus.kt =====

/** Current state reported for one movie on one linked account. */
enum class WatchStatus(val stored: String) {
    NONE("none"),
    PLAN_TO_WATCH("plan_to_watch"),
    WATCHED("watched"),
    DROPPED("dropped"),
    ;

    companion object {
        fun fromStored(value: String): WatchStatus = entries.single { it.stored == value }
    }
}

// ===== WatchStatusRepository.kt =====
data class WatchStatusSyncState(
    val activity: SimklActivities?,
    val lastCheckedAt: OffsetDateTime?,
    val revision: UUID? = null,
)

data class WatchStatusUpsert(
    val mediaId: UUID,
    val status: WatchStatus,
    val addedAt: OffsetDateTime?,
    val watchedAt: OffsetDateTime?,
)

data class WatchlistAccount(
    val id: UUID,
    val reconnectRequired: Boolean = false,
    val revision: UUID? = null,
    val initialized: Boolean = false,
    val lastCheckedAt: OffsetDateTime?,
)

@Repository
class WatchStatusRepository(private val dsl: DSLContext) {
    fun watchlistAccount(userId: UUID): WatchlistAccount? = dsl
        .select(
            LINKED_ACCOUNT.ID,
            WATCH_STATUS_SYNC.LAST_CHECKED_AT,
            LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED,
            WATCH_STATUS_SYNC.REVISION,
            WATCH_STATUS_SYNC.LAST_RECONCILED_AT,
        ).from(LINKED_ACCOUNT)
        .leftJoin(WATCH_STATUS_SYNC)
        .on(WATCH_STATUS_SYNC.ACCOUNT_ID.eq(LINKED_ACCOUNT.ID))
        .where(LINKED_ACCOUNT.USER_ID.eq(userId))
        .and(LINKED_ACCOUNT.PROVIDER.eq(ServiceProvider.simkl))
        .fetchOne {
            WatchlistAccount(
                requireNotNull(it.value1()),
                it.value3() == true,
                it.value4(),
                it.value5() != null,
                it.value2(),
            )
        }

    /** Caller holds the transaction until the cursor and all statuses are published. */
    @Transactional(propagation = Propagation.MANDATORY)
    fun lockForPublication(accountId: UUID, generation: UUID, observed: WatchStatusSyncState?): Boolean =
        lockAccount(accountId, generation) && getSyncState(accountId) == observed

    @Transactional
    fun publishWrite(active: ActiveSimklConnection, item: WatchStatusUpsert): Boolean {
        val accountId = active.connectionId
        if (!lockAccount(accountId, active.authorizationGeneration)) {
            return false
        }
        if (item.status == WatchStatus.NONE) {
            dsl
                .deleteFrom(WATCH_STATUS)
                .where(WATCH_STATUS.ACCOUNT_ID.eq(accountId))
                .and(WATCH_STATUS.MEDIA_ID.eq(item.mediaId))
                .execute()
        } else {
            upsertWatchStatuses(accountId, listOf(item))
        }
        // Fence older in-flight refreshes without claiming the entire account was checked.
        dsl
            .insertInto(WATCH_STATUS_SYNC)
            .set(WATCH_STATUS_SYNC.ACCOUNT_ID, accountId)
            .onConflict(WATCH_STATUS_SYNC.ACCOUNT_ID)
            .doUpdate()
            .set(WATCH_STATUS_SYNC.REVISION, UUID.randomUUID())
            .execute()
        return true
    }

    private fun lockAccount(accountId: UUID, generation: UUID): Boolean {
        val current = dsl
            .select(LINKED_ACCOUNT.AUTHORIZATION_GENERATION)
            .from(LINKED_ACCOUNT)
            .where(LINKED_ACCOUNT.ID.eq(accountId))
            .and(LINKED_ACCOUNT.PROVIDER.eq(ServiceProvider.simkl))
            .and(LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED.isFalse)
            .forUpdate()
            .fetchOne(LINKED_ACCOUNT.AUTHORIZATION_GENERATION)
        return current == generation
    }

    fun getSyncState(accountId: UUID): WatchStatusSyncState? {
        val row =
            dsl
                .selectFrom(WATCH_STATUS_SYNC)
                .where(WATCH_STATUS_SYNC.ACCOUNT_ID.eq(accountId))
                .fetchOne()
                ?: return null
        return WatchStatusSyncState(
            activity = row.lastReconciledAt?.let {
                SimklActivities(
                    row.remoteCursor,
                    row.moviesCursor,
                    row.plannedCursor,
                    row.completedCursor,
                    row.droppedCursor,
                    row.removedCursor,
                )
            },
            lastCheckedAt = row.lastCheckedAt,
            revision = row.revision,
        )
    }

    // The insert default provides a fresh UUID. A check without a publication keeps the saved revision.
    private fun revisionOnConflict(changed: Boolean) = if (changed) {
        DSL.excluded(WATCH_STATUS_SYNC.REVISION)
    } else {
        WATCH_STATUS_SYNC.REVISION
    }

    fun touchCheckedAt(accountId: UUID, checkedAt: OffsetDateTime, changed: Boolean = false) {
        dsl
            .insertInto(WATCH_STATUS_SYNC)
            .set(WATCH_STATUS_SYNC.ACCOUNT_ID, accountId)
            .set(WATCH_STATUS_SYNC.LAST_CHECKED_AT, checkedAt)
            .onConflict(WATCH_STATUS_SYNC.ACCOUNT_ID)
            .doUpdate()
            .set(WATCH_STATUS_SYNC.LAST_CHECKED_AT, checkedAt)
            .set(WATCH_STATUS_SYNC.REVISION, revisionOnConflict(changed))
            .execute()
    }

    fun saveSyncState(accountId: UUID, activity: SimklActivities, checkedAt: OffsetDateTime, changed: Boolean = true) {
        dsl
            .insertInto(WATCH_STATUS_SYNC)
            .set(WATCH_STATUS_SYNC.ACCOUNT_ID, accountId)
            .set(WATCH_STATUS_SYNC.REMOTE_CURSOR, activity.all)
            .set(WATCH_STATUS_SYNC.MOVIES_CURSOR, activity.moviesAll)
            .set(WATCH_STATUS_SYNC.PLANNED_CURSOR, activity.planned)
            .set(WATCH_STATUS_SYNC.COMPLETED_CURSOR, activity.completed)
            .set(WATCH_STATUS_SYNC.DROPPED_CURSOR, activity.dropped)
            .set(WATCH_STATUS_SYNC.REMOVED_CURSOR, activity.removed)
            .set(WATCH_STATUS_SYNC.LAST_CHECKED_AT, checkedAt)
            .set(WATCH_STATUS_SYNC.LAST_RECONCILED_AT, checkedAt)
            .onConflict(WATCH_STATUS_SYNC.ACCOUNT_ID)
            .doUpdate()
            .setNonKeyToExcluded()
            .set(WATCH_STATUS_SYNC.REVISION, revisionOnConflict(changed))
            .execute()
    }

    fun upsertWatchStatuses(accountId: UUID, items: List<WatchStatusUpsert>) {
        val status = WATCH_STATUS
        // Bound the number of bind parameters while keeping every chunk in the publication transaction.
        for (batch in items.chunked(1000)) {
            dsl
                .insertInto(
                    status,
                    status.ACCOUNT_ID,
                    status.MEDIA_ID,
                    status.STATUS,
                    status.ADDED_AT,
                    status.WATCHED_AT,
                ).valuesOfRows(
                    batch.map { DSL.row(accountId, it.mediaId, it.status.stored, it.addedAt, it.watchedAt) },
                ).onConflict(status.ACCOUNT_ID, status.MEDIA_ID)
                .doUpdate()
                .setNonKeyToExcluded()
                .where(
                    status.STATUS
                        .isDistinctFrom(DSL.excluded(status.STATUS))
                        .or(status.ADDED_AT.isDistinctFrom(DSL.excluded(status.ADDED_AT)))
                        .or(status.WATCHED_AT.isDistinctFrom(DSL.excluded(status.WATCHED_AT))),
                ).execute()
        }
    }

    fun retainOnlySimklIds(accountId: UUID, activeSimklIds: Set<Long>): Int {
        val account = WATCH_STATUS.ACCOUNT_ID.eq(accountId)
        if (activeSimklIds.isEmpty()) {
            return dsl.deleteFrom(WATCH_STATUS).where(account).execute()
        }
        val activeStrings = activeSimklIds.map(Long::toString)
        val activeMediaIds =
            dsl
                .select(MEDIA_EXTERNAL_ID.MEDIA_ID)
                .from(MEDIA_EXTERNAL_ID)
                .where(
                    MEDIA_EXTERNAL_ID.SOURCE
                        .eq(MovieIdNamespace.SIMKL.code)
                        .and(MEDIA_EXTERNAL_ID.EXTERNAL_ID.eq(DSL.any(DSL.value(activeStrings.toTypedArray())))),
                )
        return dsl
            .deleteFrom(WATCH_STATUS)
            .where(account.and(WATCH_STATUS.MEDIA_ID.notIn(activeMediaIds)))
            .execute()
    }
}

// ===== WatchStatusWriter.kt =====

/** Simkl also reports DROPPED on import. Vault never writes that state. */
enum class WatchStatusUpdate(val status: WatchStatus) {
    PLAN_TO_WATCH(WatchStatus.PLAN_TO_WATCH),
    WATCHED(WatchStatus.WATCHED),
    NONE(WatchStatus.NONE),
}

@Service
class WatchStatusWriter(
    private val accounts: SimklAccountAccess,
    private val media: LibraryQueries,
    private val repository: WatchStatusRepository,
    private val writes: SimklWrites,
    private val clock: Clock,
) {
    private val writeLocks = Striped.lock(256)
    private val retryAt = CacheBuilder.newBuilder().expireAfterWrite(Duration.ofHours(25)).build<UUID, Instant>()

    // Serialize the provider call and its local publication. An account cooldown never blocks another account.
    private fun writeFor(active: ActiveSimklConnection, action: () -> Unit) {
        val id = active.connectionId
        writeLocks.get(id).withLock {
            retryAt.getIfPresent(id)?.let { until ->
                val now = clock.instant()
                if (until.isAfter(now)) {
                    val seconds = Duration.between(now, until).plusNanos(999_999_999).seconds
                    throw SimklRateLimitException("Simkl write temporarily unavailable", seconds)
                }
            }
            try {
                action()
            } catch (error: SimklRateLimitException) {
                error.retryAfterSeconds?.let { retryAt.put(id, clock.instant().plusSeconds(it)) }
                throw error
            }
        }
    }

    private fun ids(movieId: UUID): SimklMovieIds {
        val ids = media.findExternalIds(movieId) ?: throw LibraryMovieNotFoundException()
        return SimklMovieIds(ids.simklId, ids.imdbId, ids.tmdbId).takeIf { it.hasAny() }
            ?: throw LibraryMovieNotFoundException()
    }

    fun checkin(userId: UUID, movieId: UUID) {
        val active = accounts.getValidConnection(userId)?.takeIf { it.canWrite } ?: return
        val movie = ids(movieId)
        writeFor(active) {
            authorized(userId, active) { writes.checkinMovie(it, movie) }
        }
    }

    fun updateMovieStatus(userId: UUID, movieId: UUID, update: WatchStatusUpdate) {
        val active = accounts.getValidConnection(userId) ?: throw ConnectionReauthorizationRequiredException()
        val movie = ids(movieId)
        writeFor(active) {
            val now = OffsetDateTime.now(clock)
            authorized(userId, active) { credentials ->
                when (update) {
                    WatchStatusUpdate.PLAN_TO_WATCH -> writes.addMovieToWatchlist(credentials, movie)
                    WatchStatusUpdate.WATCHED -> writes.markMovieWatched(credentials, movie, now)
                    WatchStatusUpdate.NONE -> writes.removeMovieFromLists(credentials, movie)
                }
            }
            val status = update.status
            val item = WatchStatusUpsert(movieId, status, now, now.takeIf { status == WatchStatus.WATCHED })
            if (!repository.publishWrite(active, item)) {
                throw ConnectionReauthorizationRequiredException()
            }
        }
    }

    private fun authorized(userId: UUID, active: ActiveSimklConnection, write: (SimklCredentials) -> Unit) {
        var current = active
        try {
            try {
                write(active.credentials)
            } catch (_: SimklUnauthorizedException) {
                current = accounts.getValidConnection(userId, active)?.takeIf {
                    it.connectionId == active.connectionId &&
                        it.authorizationGeneration == active.authorizationGeneration
                } ?: throw ConnectionReauthorizationRequiredException()
                write(current.credentials)
            }
        } catch (_: SimklInsufficientScopeException) {
            accounts.markReauthorizationRequired(userId, current)
            throw ConnectionReauthorizationRequiredException()
        } catch (_: SimklUnauthorizedException) {
            accounts.markReauthorizationRequired(userId, current)
            throw ConnectionReauthorizationRequiredException()
        }
    }
}

// ===== WatchlistController.kt =====
data class WatchlistDetailsRequest(
    @field:Size(min = 1, max = 36)
    val ids: Set<@NotNull UUID>,
)

private const val WATCHLIST_PATH = "/api/watchlist"
private const val WATCHLIST_CONTROLLER_MAX_SEARCH_LENGTH = 150
private const val WATCHLIST_CONTROLLER_MAX_CURSOR_LENGTH = 4096
private const val DEFAULT_WATCHLIST_LIMIT = "18"
private const val MAX_WATCHLIST_LIMIT = 36L

@RestController
@RequestMapping(WATCHLIST_PATH, produces = [HttpMediaType.APPLICATION_JSON_VALUE])
internal class WatchlistController(
    private val services: ServiceCatalog,
    private val watchlist: WatchlistReader,
    private val coordinator: SimklRefreshCoordinator,
    private val enrichment: SimklMovieEnrichment,
) {
    @GetMapping
    fun listWatchlist(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @RequestParam(defaultValue = "RELEASED")
        sort: WatchlistSort,
        @RequestParam(defaultValue = "")
        @Size(max = WATCHLIST_CONTROLLER_MAX_SEARCH_LENGTH)
        search: String,
        @RequestParam(required = false)
        @Size(max = WATCHLIST_CONTROLLER_MAX_CURSOR_LENGTH)
        cursor: String?,
        @RequestParam(defaultValue = DEFAULT_WATCHLIST_LIMIT)
        @Min(1)
        @Max(MAX_WATCHLIST_LIMIT)
        limit: Int,
    ): WatchlistPage = watchlist.list(principal.userId, sort, search, cursor, limit)

    @PostMapping("/refresh")
    fun refreshWatchlist(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @RequestParam(defaultValue = "false")
        force: Boolean,
    ): CompletableFuture<WatchlistRefresh> {
        requireConfigured()
        return coordinator.refreshAsync(principal.userId, force)
    }

    @PostMapping("/details")
    fun enrichWatchlist(
        @AuthenticationPrincipal
        principal: AppPrincipal,
        @Valid
        @RequestBody
        request: WatchlistDetailsRequest,
    ): CompletableFuture<Int> {
        requireConfigured()
        return enrichment.enrich(principal.userId, request.ids)
    }

    private fun requireConfigured() {
        if (!services.offers(ProviderCapability.WATCHLIST)) {
            throw ProviderNotConfiguredException()
        }
    }
}

// ===== WatchlistPage.kt =====
enum class WatchlistSort { RECENT, RELEASED, TITLE }

data class WatchlistMovie(
    val id: UUID,
    val needsDetails: Boolean,
    val title: String,
    val year: Int?,
    val backdropUrl: URI?,
    val logoUrl: URI?,
    val youtubeTrailerKey: String?,
    val runtimeMinutes: Int?,
    val genres: List<String>,
)

enum class WatchlistState { DISCONNECTED, RECONNECT_REQUIRED, PENDING, READY }

data class WatchlistPage(
    val state: WatchlistState,
    val revision: UUID?,
    val lastCheckedAt: Instant?,
    val items: List<WatchlistMovie>,
    val nextCursor: String?,
)

data class WatchlistRefresh(
    val revision: UUID?,
    val lastCheckedAt: Instant?,
)

// ===== WatchlistProperties.kt =====
@ConfigurationProperties("app.watchlist")
class WatchlistProperties(
    val activitiesCheckInterval: Duration = Duration.ofMinutes(15),
    val detailConcurrency: Int = 4,
    val metadata: WatchlistMetadataPolicy = WatchlistMetadataPolicy(),
    val tokenRefreshLeeway: Duration = Duration.ofHours(24),
) {
    init {
        require(activitiesCheckInterval.isPositive) { "app.watchlist.activities-check-interval must be positive" }
        require(detailConcurrency > 0) { "app.watchlist.detail-concurrency must be positive" }
        require(!tokenRefreshLeeway.isNegative) { "app.watchlist.token-refresh-leeway must not be negative" }
    }
}

class WatchlistMetadataPolicy(
    val recent: Duration = Duration.ofDays(7),
    val older: Duration = Duration.ofDays(90),
    val undated: Duration = Duration.ofDays(30),
    val missing: Duration = Duration.ofDays(1),
    val failed: Duration = Duration.ofMinutes(5),
) {
    init {
        require(listOf(recent, older, undated, missing, failed).all { it.isPositive }) {
            "app.watchlist.metadata intervals must be positive"
        }
    }
}

// ===== WatchlistQueries.kt =====
data class WatchlistRow(
    val mediaId: UUID,
    val title: String,
    val year: Int?,
    val backdropUrl: String?,
    val posterUrl: String?,
    val logoUrl: String?,
    val youtubeTrailerKey: String?,
    val runtimeMinutes: Int?,
    val genres: List<String>,
    val needsDetails: Boolean,
)

@Repository
class WatchlistQueries(
    private val dsl: DSLContext,
    private val clock: Clock,
    settings: WatchlistProperties,
) {
    private val freshness = settings.metadata

    fun missingMovieDetails(userId: UUID, ids: Set<UUID>): List<Long> = dsl
        .select(MEDIA_EXTERNAL_ID.EXTERNAL_ID)
        .from(WATCH_STATUS)
        .join(MEDIA)
        .on(MEDIA.ID.eq(WATCH_STATUS.MEDIA_ID))
        .join(LINKED_ACCOUNT)
        .on(LINKED_ACCOUNT.ID.eq(WATCH_STATUS.ACCOUNT_ID))
        .join(MEDIA_EXTERNAL_ID)
        .on(MEDIA_EXTERNAL_ID.MEDIA_ID.eq(WATCH_STATUS.MEDIA_ID))
        .leftJoin(MEDIA_METADATA_SYNC)
        .on(
            MEDIA_METADATA_SYNC.MEDIA_ID
                .eq(WATCH_STATUS.MEDIA_ID)
                .and(MEDIA_METADATA_SYNC.SOURCE.eq(MetadataSource.SIMKL.code)),
        ).where(LINKED_ACCOUNT.USER_ID.eq(userId))
        .and(LINKED_ACCOUNT.PROVIDER.eq(ServiceProvider.simkl))
        .and(WATCH_STATUS.STATUS.eq(WatchStatus.PLAN_TO_WATCH.stored))
        .and(MEDIA_EXTERNAL_ID.SOURCE.eq(MovieIdNamespace.SIMKL.code))
        .and(LINKED_ACCOUNT.REAUTHORIZATION_REQUIRED.isFalse)
        .and(MEDIA.ID.`in`(ids))
        .and(needsDetails())
        .fetch { requireNotNull(it.value1()).toLong() }

    fun plannedMovies(
        accountId: UUID,
        sort: WatchlistSort,
        search: String,
        cursor: String?,
        limit: Int,
    ): CursorPage<WatchlistRow> {
        val release = MEDIA.RELEASED_DATE
        val scope = UUID.nameUUIDFromBytes("$accountId|$sort|${search.trim()}".toByteArray())
        val position = cursor?.let { WatchlistCursor.decode(scope, it, sort) }
        // Keep upcoming titles in the same bucket if the next page is fetched after midnight.
        val today = position?.asOf ?: LocalDate.now(clock)
        val condition = WATCH_STATUS.ACCOUNT_ID
            .eq(accountId)
            .and(WATCH_STATUS.STATUS.eq(WatchStatus.PLAN_TO_WATCH.stored))
            .and(
                if (search.isBlank()) {
                    DSL.noCondition()
                } else {
                    MEDIA.TITLE.containsIgnoreCase(search.trim())
                },
            )
        val group = DSL.`when`(release.le(today), 0).`when`(release.isNotNull, 1).otherwise(2)
        // A fixed origin keeps the key stable between page requests on different days.
        val day = DSL.localDateDiff(release, DSL.value(LocalDate.EPOCH))
        val releaseKey = DSL
            .`when`(release.le(today), day.neg())
            .`when`(release.isNotNull, day)
            .otherwise(DSL.coalesce(MEDIA.YEAR, 0).neg())
        val added = DSL.coalesce(WATCH_STATUS.ADDED_AT, OffsetDateTime.parse("1970-01-01T00:00:00Z"))
        return when (sort) {
            WatchlistSort.RELEASED -> page(
                condition,
                scope,
                position,
                today,
                limit,
                group,
                releaseKey,
                String::toInt,
            )

            WatchlistSort.RECENT -> page(
                condition,
                scope,
                position,
                today,
                limit,
                DSL.`when`(WATCH_STATUS.ADDED_AT.isNull, 1).otherwise(0),
                added,
                OffsetDateTime::parse,
                recent = true,
            )

            WatchlistSort.TITLE -> page(
                condition,
                scope,
                position,
                today,
                limit,
                DSL.inline(0),
                DSL.lower(MEDIA.TITLE),
                { it },
            )
        }
    }

    private fun needsDetails(): Condition {
        val today = LocalDate.now(clock)
        val now = OffsetDateTime.now(clock)
        val cutoff = DSL
            .`when`(MEDIA.RELEASED_DATE.isNull, now.minus(freshness.undated))
            .`when`(MEDIA.RELEASED_DATE.ge(today.minusDays(30)), now.minus(freshness.recent))
            .otherwise(now.minus(freshness.older))
        return DSL
            .coalesce(MEDIA_METADATA_SYNC.SCHEMA_VERSION, 0)
            .lt(SIMKL_METADATA_SCHEMA_VERSION)
            .or(MEDIA_METADATA_SYNC.SYNCED_AT.lt(cutoff))
    }

    private fun <T> page(
        condition: Condition,
        scope: UUID,
        position: WatchlistCursor?,
        today: LocalDate,
        limit: Int,
        bucket: Field<Int>,
        key: Field<T>,
        parse: (String) -> T,
        recent: Boolean = false,
    ): CursorPage<WatchlistRow> {
        val after = if (position == null) {
            DSL.noCondition()
        } else {
            val value = runCatching { parse(position.key) }.getOrElse { throw InvalidCursorException() }
            val beyond = if (recent) {
                key.lt(value)
            } else {
                key.gt(value)
            }
            bucket.gt(position.bucket).or(
                bucket.eq(position.bucket).and(
                    beyond.or(key.eq(value).and(MEDIA.ID.gt(position.id))),
                ),
            )
        }
        val rank = bucket.`as`("sort_bucket")
        val sortKey = key.`as`("sort_key")
        // The cursor encodes null dates as a separate bucket. Native null ordering is equivalent
        // and lets PostgreSQL use watch_status_account_status_added_idx for the recent page.
        val ordering = if (recent) {
            listOf(WATCH_STATUS.ADDED_AT.desc().nullsLast(), WATCH_STATUS.MEDIA_ID.asc())
        } else {
            listOf(rank.asc(), sortKey.asc(), MEDIA.ID.asc())
        }
        val simklExt = MEDIA_EXTERNAL_ID.`as`("simkl_ext")
        // A confirmed watchlist write can precede the import of the Simkl ID needed for enrichment.
        val details = DSL.field(simklExt.EXTERNAL_ID.isNotNull.and(needsDetails())).`as`("needs_details")
        val fetched =
            dsl
                .select(
                    MEDIA.ID,
                    rank,
                    sortKey,
                    details,
                    MEDIA.TITLE,
                    MEDIA.YEAR,
                    MEDIA.BACKDROP_URL,
                    MEDIA.POSTER_URL,
                    MEDIA.LOGO_URL,
                    MEDIA.YOUTUBE_TRAILER_KEY,
                    MEDIA.RUNTIME_MINUTES,
                    MEDIA.GENRES,
                ).from(WATCH_STATUS)
                .join(MEDIA)
                .on(MEDIA.ID.eq(WATCH_STATUS.MEDIA_ID))
                .leftJoin(simklExt)
                .on(simklExt.MEDIA_ID.eq(MEDIA.ID).and(simklExt.SOURCE.eq(MovieIdNamespace.SIMKL.code)))
                .leftJoin(MEDIA_METADATA_SYNC)
                .on(
                    MEDIA_METADATA_SYNC.MEDIA_ID
                        .eq(
                            MEDIA.ID,
                        ).and(MEDIA_METADATA_SYNC.SOURCE.eq(MetadataSource.SIMKL.code)),
                ).where(condition.and(after))
                .orderBy(ordering)
                .limit(limit + 1)
                .fetch()

        val slice = fetched.take(limit)
        val cursor = if (fetched.size > limit) {
            val last = slice.last()
            WatchlistCursor(
                today,
                requireNotNull(last[rank]),
                requireNotNull(last[MEDIA.ID]),
                requireNotNull(last[sortKey]).toString(),
            ).encode(scope)
        } else {
            null
        }
        val rows =
            slice.map { record ->
                WatchlistRow(
                    mediaId = requireNotNull(record[MEDIA.ID]),
                    title = requireNotNull(record[MEDIA.TITLE]),
                    year = record[MEDIA.YEAR],
                    backdropUrl = record[MEDIA.BACKDROP_URL],
                    posterUrl = record[MEDIA.POSTER_URL],
                    logoUrl = record[MEDIA.LOGO_URL],
                    youtubeTrailerKey = record[MEDIA.YOUTUBE_TRAILER_KEY],
                    runtimeMinutes = record[MEDIA.RUNTIME_MINUTES],
                    genres = record[MEDIA.GENRES]?.filterNotNull() ?: emptyList(),
                    needsDetails = record[details] == true,
                )
            }
        return CursorPage(rows, cursor)
    }
}

private data class WatchlistCursor(
    val asOf: LocalDate,
    val bucket: Int,
    val id: UUID,
    val key: String,
) {
    fun encode(scope: UUID): String = Base64
        .getUrlEncoder()
        .withoutPadding()
        .encodeToString("$scope|$asOf|$bucket|$id|$key".toByteArray())

    companion object {
        fun decode(scope: UUID, raw: String, sort: WatchlistSort): WatchlistCursor = try {
            val parts = Base64
                .getUrlDecoder()
                .decode(raw)
                .decodeToString(throwOnInvalidSequence = true)
                .split('|', limit = 5)
            require(parts.size == 5 && parts.first() == scope.toString())
            val bucket = parts[2].toInt()
            val lastBucket = when (sort) {
                WatchlistSort.RELEASED -> 2
                WatchlistSort.RECENT -> 1
                WatchlistSort.TITLE -> 0
            }
            require(bucket in 0..lastBucket)
            val date = LocalDate.parse(parts[1])
            require(date.year in 1..9999)
            WatchlistCursor(date, bucket, UUID.fromString(parts[3]), parts[4])
        } catch (_: DateTimeException) {
            throw InvalidCursorException()
        } catch (_: CharacterCodingException) {
            throw InvalidCursorException()
        } catch (_: IllegalArgumentException) {
            throw InvalidCursorException()
        }
    }
}

// ===== WatchlistReader.kt =====
@Service
class WatchlistReader(
    private val queries: WatchlistQueries,
    private val repository: WatchStatusRepository,
) {
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun list(userId: UUID, sort: WatchlistSort, search: String, cursor: String?, limit: Int): WatchlistPage {
        val account = repository.watchlistAccount(userId)
            ?: return WatchlistPage(WatchlistState.DISCONNECTED, null, null, emptyList(), null)
        if (account.reconnectRequired) {
            return WatchlistPage(WatchlistState.RECONNECT_REQUIRED, null, null, emptyList(), null)
        }
        val page = queries.plannedMovies(account.id, sort, search, cursor, limit)
        return WatchlistPage(
            state = if (account.initialized) {
                WatchlistState.READY
            } else {
                WatchlistState.PENDING
            },
            revision = account.revision,
            lastCheckedAt = account.lastCheckedAt?.toInstant(),
            items = page.items.map(::toWatchlistMovie),
            nextCursor = page.nextCursor,
        )
    }

    private fun toWatchlistMovie(row: WatchlistRow): WatchlistMovie = WatchlistMovie(
        id = row.mediaId,
        needsDetails = row.needsDetails,
        title = row.title,
        year = row.year,
        backdropUrl = row.backdropUrl?.let(::parseUriOrNull) ?: row.posterUrl?.let(::parseUriOrNull),
        logoUrl = row.logoUrl?.let(::parseUriOrNull),
        youtubeTrailerKey = row.youtubeTrailerKey,
        runtimeMinutes = row.runtimeMinutes,
        genres = row.genres,
    )

    private fun parseUriOrNull(raw: String): URI? = runCatching { URI.create(raw) }.getOrNull()
}

// ===== WorkflowOptions.kt =====
internal fun childWorkflowOptions(workflowId: String, taskQueue: String): ChildWorkflowOptions = ChildWorkflowOptions
    .newBuilder()
    .setWorkflowId(workflowId)
    .setTaskQueue(taskQueue)
    .setParentClosePolicy(ParentClosePolicy.PARENT_CLOSE_POLICY_REQUEST_CANCEL)
    .setCancellationType(ChildWorkflowCancellationType.WAIT_CANCELLATION_COMPLETED)
    .build()

internal fun syncWorkflowOptions(userId: UUID, connectionId: UUID, taskQueue: String): WorkflowOptions = WorkflowOptions
    .newBuilder()
    .setWorkflowId(connectionSyncWorkflowId(userId, connectionId))
    .setTaskQueue(taskQueue)
    .setWorkflowIdReusePolicy(WorkflowIdReusePolicy.WORKFLOW_ID_REUSE_POLICY_ALLOW_DUPLICATE)
    .build()

internal fun scheduledWorkflowOptions(workflowId: String, taskQueue: String): WorkflowOptions = WorkflowOptions
    .newBuilder()
    .setWorkflowId(workflowId)
    .setTaskQueue(taskQueue)
    .build()

internal fun workflowTarget(workflowId: String, runId: String): WorkflowTargetOptions = WorkflowTargetOptions
    .newBuilder()
    .setWorkflowId(workflowId)
    .setRunId(runId)
    .build()
