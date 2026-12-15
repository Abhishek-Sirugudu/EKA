package com.mudassirshahzad.eka.api;

import java.time.Instant;
import com.mudassirshahzad.eka.domain.auth.RefreshTokenRepository;
import com.mudassirshahzad.eka.domain.auth.RefreshToken;
import com.mudassirshahzad.eka.domain.auth.SessionId;
import com.mudassirshahzad.eka.api.security.JwtTokenProvider;
import com.mudassirshahzad.eka.application.generation.GenerationService;
import com.mudassirshahzad.eka.application.retrieval.RetrievalService;
import com.mudassirshahzad.eka.domain.chunk.ChunkId;
import com.mudassirshahzad.eka.domain.conversation.Citation;
import com.mudassirshahzad.eka.domain.generation.model.GeneratedResponse;
import com.mudassirshahzad.eka.domain.query.MetadataFilter;
import com.mudassirshahzad.eka.domain.retrieval.model.RetrievalOptions;
import com.mudassirshahzad.eka.domain.retrieval.model.RetrievalResult;
import com.mudassirshahzad.eka.domain.retrieval.port.RetrievalPort;
import com.mudassirshahzad.eka.domain.shared.AuditLog;
import com.mudassirshahzad.eka.domain.shared.AuditLogRepository;
import com.mudassirshahzad.eka.domain.shared.PageRequest;
import com.mudassirshahzad.eka.domain.shared.TenantId;
import com.mudassirshahzad.eka.domain.user.UserId;
import com.mudassirshahzad.eka.domain.user.UserRole;
import com.mudassirshahzad.eka.infrastructure.persistence.postgres.entity.ChunkEntity;
import com.mudassirshahzad.eka.infrastructure.persistence.postgres.entity.DocumentEntity;
import com.mudassirshahzad.eka.infrastructure.persistence.postgres.entity.TenantEntity;
import com.mudassirshahzad.eka.infrastructure.persistence.postgres.entity.UserEntity;
import com.mudassirshahzad.eka.infrastructure.persistence.postgres.repository.ChunkJpaRepository;
import com.mudassirshahzad.eka.infrastructure.persistence.postgres.repository.DocumentJpaRepository;
import com.mudassirshahzad.eka.infrastructure.persistence.postgres.repository.TenantJpaRepository;
import com.mudassirshahzad.eka.infrastructure.persistence.postgres.repository.UserJpaRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The project's first {@code @SpringBootTest} (P05.1) that boots the complete application
 * context (every controller, service, and adapter wired exactly as in production) and drives a
 * real HTTP request through the real dispatcher servlet, the real
 * {@link com.mudassirshahzad.eka.api.config.SecurityConfig} filter chain â€” real JWT issuance and
 * validation as of P05.2, not the earlier permissive seam â€” the real {@code RagOrchestrationService},
 * and real Postgres persistence (Testcontainers).
 *
 * <p>{@link RetrievalService} and {@link GenerationService} are mocked â€” not because their
 * internals are untested (they have their own dedicated unit test suites), but because
 * exercising them for real here would require live Weaviate and Ollama instances, which would
 * make this test slow, flaky, and environment-dependent for no additional coverage: what this
 * test needs to prove is that P05.1's new wiring (orchestrator, REST layer, persistence) is
 * correct, with the already-proven lower pipeline standing in as a trusted collaborator.
 *
 * <p>As of P05.3, this is also the only place the full chain â€” JWT â†’ authentication â†’
 * role authorization ({@code AuthorizationInterceptor}) â†’ application (tenant/ownership check,
 * ADR TN01) â†’ real Postgres persistence â†’ response â€” is exercised together against a real
 * database, rather than against mocked collaborators.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RagEndToEndIT {

    @Autowired private MockMvc          mockMvc;
    @Autowired private ObjectMapper     objectMapper;
    @Autowired private JwtTokenProvider jwtTokenProvider;
    @Autowired private MeterRegistry    meterRegistry;
    @Autowired private TenantJpaRepository   tenantJpaRepository;
    @Autowired private UserJpaRepository     userJpaRepository;
    @Autowired private DocumentJpaRepository documentJpaRepository;
    @Autowired private ChunkJpaRepository    chunkJpaRepository;
    @Autowired private RefreshTokenRepository refreshTokenRepository;
    @Autowired private AuditLogRepository     auditLogRepository;
    @Autowired @Qualifier("tsRankRetrieval") private RetrievalPort tsRankRetrievalPort;

    @MockitoBean private RetrievalService  retrievalService;
    @MockitoBean private GenerationService generationService;

    @Test
    void fullChatTurn_createConversation_sendMessage_persistsBothSidesAndReturnsCitedAnswer() throws Exception {
        TenantEntity tenant = persistTenant();
        UserEntity   user   = persistUser(tenant);
        ChunkEntity  chunk  = persistChunk(tenant, user);
        String       bearerToken = tokenFor(user.getId(), tenant.getId(), Set.of(UserRole.USER));

        Citation citation = Citation.of(ChunkId.of(chunk.getId()), 0.88);
        when(retrievalService.retrieve(any())).thenReturn(
                RetrievalResult.empty("hybrid", 5L, "what is retrieval augmented generation?"));
        when(generationService.generate(any())).thenReturn(new GeneratedResponse(
                "RAG combines retrieval with generation.", List.of(citation), "qwen3", 77, 150L));

        // 1. Create a conversation.
        MvcResult createResult = mockMvc.perform(post("/api/v1/conversations")
                        .header("Authorization", "Bearer " + bearerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"E2E test chat"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode created = objectMapper.readTree(createResult.getResponse().getContentAsString());
        UUID conversationId = UUID.fromString(created.get("id").asText());

        // 2. Send a message â€” drives the full RAG orchestration path.
        MvcResult messageResult = mockMvc.perform(post("/api/v1/conversations/{id}/messages", conversationId)
                        .header("Authorization", "Bearer " + bearerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"content":"What is retrieval augmented generation?"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("RAG combines retrieval with generation."))
                .andExpect(jsonPath("$.citations[0].chunkId").value(citation.chunkId().value().toString()))
                .andExpect(jsonPath("$.modelName").value("qwen3"))
                .andReturn();
        JsonNode answer = objectMapper.readTree(messageResult.getResponse().getContentAsString());
        assertThat(answer.get("totalTokens").asInt()).isEqualTo(77);

        // 3. Fetch the conversation â€” proves BOTH sides of the turn were actually persisted,
        //    not just returned in the response.
        mockMvc.perform(get("/api/v1/conversations/{id}", conversationId)
                        .header("Authorization", "Bearer " + bearerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages", org.hamcrest.Matchers.hasSize(2)))
                .andExpect(jsonPath("$.messages[0].role").value("USER"))
                .andExpect(jsonPath("$.messages[0].content").value("What is retrieval augmented generation?"))
                .andExpect(jsonPath("$.messages[1].role").value("ASSISTANT"))
                .andExpect(jsonPath("$.messages[1].content").value("RAG combines retrieval with generation."))
                .andExpect(jsonPath("$.messages[1].citations[0].chunkId")
                        .value(citation.chunkId().value().toString()));

        // P05.4: proves the Observation-based orchestration timer (ADR OB02) actually recorded
        // this real request â€” not just that the code compiles â€” and that Spring Boot's own
        // auto-instrumented http.server.requests metric is active, so "request counts/response
        // times" needs no custom counter of its own.
        assertThat(meterRegistry.find("eka.orchestration").timer()).isNotNull();
        assertThat(meterRegistry.find("eka.orchestration").timer().count()).isGreaterThanOrEqualTo(1);
        assertThat(meterRegistry.find("http.server.requests").timers()).isNotEmpty();
    }

    @Test
    void response_carriesCorrelationIdHeader() throws Exception {
        // P05.4, ADR OB03: every response â€” including one from a permitAll, unauthenticated
        // endpoint â€” carries a correlation ID, proving CorrelationIdFilter runs before Spring
        // Security's own filters, not just before JwtAuthenticationFilter.
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Correlation-Id"));
    }

    @Test
    void actuatorHealth_isPubliclyReachable_andReportsUp() throws Exception {
        // DB is the only health contributor active in the test profile (ollama/weaviate disabled â€”
        // see application.yml's test profile block, since no live instances run in tests).
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void actuatorInfo_isPubliclyReachable() throws Exception {
        // build.version comes from build-info.properties (springBoot { buildInfo() },
        // v0.6.1 ADR EX03) â€” generated from build.gradle's `version` at build time, so this
        // assertion also proves the single-source-of-truth wiring actually works, not just that
        // the endpoint is reachable.
        mockMvc.perform(get("/actuator/info"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.app.name").value("Project EKA"))
                .andExpect(jsonPath("$.build.version").exists());
    }

    @Test
    void unauthenticatedRequest_isRejected_realSecurityConfig() throws Exception {
        // No Authorization header at all â€” proves P05.2's real JWT-based filter chain is actually
        // active end-to-end (not just unit-tested against the filter chain in isolation), and that
        // ADR O05's temporary permissive seam is genuinely gone, not merely superseded on paper.
        mockMvc.perform(get("/api/v1/conversations/{id}", UUID.randomUUID()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void crossTenantAccess_returnsNotFound_realDatabaseProof() throws Exception {
        // Tenant A creates a conversation; Tenant B (a completely different, real, persisted
        // tenant/user pair) holds a validly-signed token and tries to read it. Proves ADR TN01's
        // tenant check against a real ConversationRepository/Postgres round trip, not a mock.
        TenantEntity tenantA = persistTenant();
        UserEntity   userA   = persistUser(tenantA);
        String       tokenA  = tokenFor(userA.getId(), tenantA.getId(), Set.of(UserRole.USER));

        MvcResult createResult = mockMvc.perform(post("/api/v1/conversations")
                        .header("Authorization", "Bearer " + tokenA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"Tenant A's private chat"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        UUID conversationId = UUID.fromString(
                objectMapper.readTree(createResult.getResponse().getContentAsString()).get("id").asText());

        TenantEntity tenantB = persistTenant();
        UserEntity   userB   = persistUser(tenantB);
        String       tokenB  = tokenFor(userB.getId(), tenantB.getId(), Set.of(UserRole.USER));

        mockMvc.perform(get("/api/v1/conversations/{id}", conversationId)
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isNotFound());
    }

    @Test
    void anotherUserInSameTenant_cannotReadConversation_realDatabaseProof() throws Exception {
        // Distinct from the cross-tenant case above: same tenant, different owning user â€” proves
        // ownership scoping (findByIdAndUserId), not the tenant check, is what's rejecting this.
        TenantEntity tenant = persistTenant();
        UserEntity   owner  = persistUser(tenant);
        UserEntity   other  = persistUser(tenant);
        String       ownerToken = tokenFor(owner.getId(), tenant.getId(), Set.of(UserRole.USER));
        String       otherToken = tokenFor(other.getId(), tenant.getId(), Set.of(UserRole.USER));

        MvcResult createResult = mockMvc.perform(post("/api/v1/conversations")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"owner's chat"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        UUID conversationId = UUID.fromString(
                objectMapper.readTree(createResult.getResponse().getContentAsString()).get("id").asText());

        mockMvc.perform(get("/api/v1/conversations/{id}", conversationId)
                        .header("Authorization", "Bearer " + otherToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void viewerRole_cannotCreateConversation_realFilterChain() throws Exception {
        // The role check itself still happens purely off the token's embedded claims (ADR AZ02),
        // before the controller or the database is reached. A real tenant/user is persisted only
        // because WP-2 made a live session a precondition of authentication at all (ADR RT01) â€”
        // without one the request would be rejected as unauthenticated (401) and never reach the
        // role check this test exists to prove.
        TenantEntity tenant = persistTenant();
        UserEntity   viewer = persistUser(tenant);
        String viewerToken = tokenFor(viewer.getId(), tenant.getId(), Set.of(UserRole.VIEWER));

        mockMvc.perform(post("/api/v1/conversations")
                        .header("Authorization", "Bearer " + viewerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"should be rejected"}
                                """))
                .andExpect(status().isForbidden());
    }

    @Test
    void bootstrapThenLogin_realPasswordHashRoundTrip() throws Exception {
        // P06.1: proves the real chain, not a mock â€” bootstrap's PasswordEncoder.encode(...)
        // output must be verifiable by AuthenticateUserUseCase's real PasswordEncoder.matches(...)
        // on a genuinely separate request, against a real Postgres-persisted row.
        TenantEntity tenant = persistTenant();
        String email = "admin-" + UUID.randomUUID() + "@example.com";

        mockMvc.perform(post("/api/v1/admin/bootstrap")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"%s","email":"%s","password":"bootstrap123"}
                                """.formatted(tenant.getId(), email)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.roles[0]").value("ADMIN"));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"%s","email":"%s","password":"bootstrap123"}
                                """.formatted(tenant.getId(), email)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty());
    }

    @Test
    void bootstrap_secondCallOnSameTenant_returnsBadRequest_realDatabaseProof() throws Exception {
        // Proves the "only once per tenant" guard against a real existsByTenantId query, not a
        // mocked repository â€” the first call genuinely persists a row the second call must see.
        TenantEntity tenant = persistTenant();

        mockMvc.perform(post("/api/v1/admin/bootstrap")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"%s","email":"first-admin@example.com","password":"bootstrap123"}
                                """.formatted(tenant.getId())))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/admin/bootstrap")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"%s","email":"second-admin@example.com","password":"bootstrap123"}
                                """.formatted(tenant.getId())))
                .andExpect(status().isBadRequest());
    }

    @Test
    void getDocument_crossTenantAccess_returnsNotFound_realDatabaseProof() throws Exception {
        // Mirrors the conversation cross-tenant proof above, applied to the new document
        // endpoint â€” DocumentApplicationService.getDocument is tenant-scoped, not owner-scoped
        // (documents are shared tenant knowledge-base content), so this proves the tenant
        // boundary specifically, against a real DocumentRepository/Postgres round trip.
        TenantEntity tenantA   = persistTenant();
        UserEntity   ownerA    = persistUser(tenantA);
        DocumentEntity document = persistDocument(tenantA, ownerA);

        TenantEntity tenantB = persistTenant();
        UserEntity   userB   = persistUser(tenantB);
        String       tokenB  = tokenFor(userB.getId(), tenantB.getId(), Set.of(UserRole.USER));

        mockMvc.perform(get("/api/v1/documents/{id}", document.getId())
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isNotFound());
    }

    @Test
    void getDocument_sameTenant_anyRole_isReadable_realDatabaseProof() throws Exception {
        // Confirms the deliberate design (DocumentController Javadoc, P06.1): documents are
        // tenant-wide readable, not owner-scoped like conversations â€” any authenticated role in
        // the same tenant can read another user's uploaded document.
        TenantEntity tenant = persistTenant();
        UserEntity   owner  = persistUser(tenant);
        UserEntity   reader = persistUser(tenant);
        DocumentEntity document = persistDocument(tenant, owner);
        String readerToken = tokenFor(reader.getId(), tenant.getId(), Set.of(UserRole.VIEWER));

        mockMvc.perform(get("/api/v1/documents/{id}", document.getId())
                        .header("Authorization", "Bearer " + readerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.filename").value("policy.pdf"));
    }

    @Test
    void getDocument_wrongClassificationForCallerRole_returnsNotFound_realDatabaseProof() throws Exception {
        // The literal Phase 6 exit criterion: "retrieval results are provably scoped by
        // document-level authorization... a wrong-classification request is denied" â€” proven
        // here against a real Postgres row and a real HTTP round trip, not a mock. VIEWER's
        // clearance tops out at INTERNAL (RoleBasedClassificationPolicyAdapter); RESTRICTED is
        // above it, so the same-tenant, correctly-authenticated caller still gets 404 â€” identical
        // to the tenant/ownership-mismatch anti-enumeration precedent (ADR OW01), never a 403.
        TenantEntity tenant = persistTenant();
        UserEntity   owner  = persistUser(tenant);
        UserEntity   reader = persistUser(tenant);
        DocumentEntity restrictedDocument = persistDocument(tenant, owner, "RESTRICTED");
        String readerToken = tokenFor(reader.getId(), tenant.getId(), Set.of(UserRole.VIEWER));

        mockMvc.perform(get("/api/v1/documents/{id}", restrictedDocument.getId())
                        .header("Authorization", "Bearer " + readerToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void getDocument_sufficientClearanceForCallerRole_isReadable_realDatabaseProof() throws Exception {
        // Same RESTRICTED document as above; an ADMIN in the same tenant is cleared to read it â€”
        // proves denial above is genuinely classification-driven, not merely "always 404."
        TenantEntity tenant = persistTenant();
        UserEntity   owner  = persistUser(tenant);
        UserEntity   admin  = persistUser(tenant);
        DocumentEntity restrictedDocument = persistDocument(tenant, owner, "RESTRICTED");
        String adminToken = tokenFor(admin.getId(), tenant.getId(), Set.of(UserRole.ADMIN));

        mockMvc.perform(get("/api/v1/documents/{id}", restrictedDocument.getId())
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.classification").value("RESTRICTED"));
    }

    @Test
    void listDocuments_excludesDocumentsAboveCallerClearance_realDatabaseProof() throws Exception {
        // Proves the classification bound is enforced inside the listing query itself (not a
        // post-fetch filter that would silently break pagination) â€” a real Postgres row above the
        // caller's clearance never appears in the page at all.
        TenantEntity tenant = persistTenant();
        UserEntity   owner  = persistUser(tenant);
        persistDocument(tenant, owner, "PUBLIC");
        persistDocument(tenant, owner, "RESTRICTED");
        UserEntity   viewer = persistUser(tenant);
        String viewerToken = tokenFor(viewer.getId(), tenant.getId(), Set.of(UserRole.VIEWER));

        mockMvc.perform(get("/api/v1/documents").header("Authorization", "Bearer " + viewerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].classification").value("PUBLIC"));
    }

    @Test
    void deleteConversation_thenGet_returnsNotFound_realDatabaseProof() throws Exception {
        // Proves the new DELETE route's soft-delete actually reaches Postgres â€” a subsequent GET
        // through the real findByIdAndUserId query no longer finds it, not just that DELETE
        // itself returned 204.
        TenantEntity tenant = persistTenant();
        UserEntity   user   = persistUser(tenant);
        String       token  = tokenFor(user.getId(), tenant.getId(), Set.of(UserRole.USER));

        MvcResult createResult = mockMvc.perform(post("/api/v1/conversations")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"to be deleted"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        UUID conversationId = UUID.fromString(
                objectMapper.readTree(createResult.getResponse().getContentAsString()).get("id").asText());

        mockMvc.perform(delete("/api/v1/conversations/{id}", conversationId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/conversations/{id}", conversationId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
    }

    @Test
    void listConversations_returnsOnlyCallersOwnConversations_realDatabaseProof() throws Exception {
        TenantEntity tenant = persistTenant();
        UserEntity   userA  = persistUser(tenant);
        UserEntity   userB  = persistUser(tenant);
        String       tokenA = tokenFor(userA.getId(), tenant.getId(), Set.of(UserRole.USER));
        String       tokenB = tokenFor(userB.getId(), tenant.getId(), Set.of(UserRole.USER));

        mockMvc.perform(post("/api/v1/conversations")
                        .header("Authorization", "Bearer " + tokenA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"A's chat"}
                                """))
                .andExpect(status().isCreated());

        mockMvc.perform(get("/api/v1/conversations")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", org.hamcrest.Matchers.hasSize(0)));

        mockMvc.perform(get("/api/v1/conversations")
                        .header("Authorization", "Bearer " + tokenA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", org.hamcrest.Matchers.hasSize(1)))
                .andExpect(jsonPath("$.content[0].title").value("A's chat"));
    }

    /**
     * Mints an access token backed by a real session row.
     *
     * <p>As of WP-2 a signed token is no longer sufficient on its own â€” {@code JwtAuthenticationFilter}
     * re-checks that the session behind the {@code sid} claim is still active, so a token minted
     * without a persisted session is correctly rejected. Roles stay an explicit parameter rather
     * than being read back from the user row, so each test keeps controlling the role under test.
     */
    private String tokenFor(java.util.UUID userId, java.util.UUID tenantId, Set<UserRole> roles) {
        SessionId sessionId = SessionId.generate();
        Instant   now       = Instant.now();
        refreshTokenRepository.save(RefreshToken.issue(
                sessionId, UserId.of(userId), TenantId.of(tenantId),
                "raw-refresh-" + sessionId, now, now.plusSeconds(3_600)));
        return jwtTokenProvider.generateAccessToken(
                UserId.of(userId), TenantId.of(tenantId), roles, sessionId);
    }

    private TenantEntity persistTenant() {
        TenantEntity tenant = TenantEntity.builder()
                .name("Acme").slug("acme-" + UUID.randomUUID()).active(true).build();
        tenant.setId(UUID.randomUUID());
        return tenantJpaRepository.save(tenant);
    }

    private UserEntity persistUser(TenantEntity tenant) {
        UserEntity user = UserEntity.builder()
                .tenant(tenant).email(UUID.randomUUID() + "@example.com")
                .passwordHash("hash").active(true).build();
        user.setId(UUID.randomUUID());
        return userJpaRepository.save(user);
    }

    private DocumentEntity persistDocument(TenantEntity tenant, UserEntity owner) {
        return persistDocument(tenant, owner, "PUBLIC");
    }

    private DocumentEntity persistDocument(TenantEntity tenant, UserEntity owner, String classification) {
        DocumentEntity document = DocumentEntity.builder()
                .tenant(tenant).owner(owner)
                .filename("policy.pdf").format("PDF").status("INDEXED")
                .classification(classification)
                .build();
        document.setId(UUID.randomUUID());
        return documentJpaRepository.save(document);
    }

    /**
     * Citations carry a real FK to {@code chunks} (see {@code citations_chunk_id_fkey}) â€” by the
     * time P05.1 is in real use, chunks always come from the already-covered ingestion pipeline
     * (P04.13), so a genuine end-to-end proof seeds one rather than fabricating a random UUID.
     */
    private ChunkEntity persistChunk(TenantEntity tenant, UserEntity owner) {
        DocumentEntity document = DocumentEntity.builder()
                .tenant(tenant).owner(owner)
                .filename("policy.pdf").format("PDF").status("INDEXED")
                .classification("PUBLIC")
                .build();
        document.setId(UUID.randomUUID());
        documentJpaRepository.save(document);

        ChunkEntity chunk = ChunkEntity.builder()
                .document(document).tenant(tenant)
                .sequenceNumber(0)
                .content("RAG combines retrieval with generation for grounded answers.")
                .chunkingStrategy("SENTENCE_WINDOW")
                .build();
        chunk.setId(UUID.randomUUID());
        return chunkJpaRepository.save(chunk);
    }

    private ChunkEntity persistChunk(DocumentEntity document, TenantEntity tenant, String content) {
        ChunkEntity chunk = ChunkEntity.builder()
                .document(document).tenant(tenant)
                .sequenceNumber(0)
                .content(content)
                .chunkingStrategy("SENTENCE_WINDOW")
                .build();
        chunk.setId(UUID.randomUUID());
        return chunkJpaRepository.save(chunk);
    }

    @Test
    void logout_killsAnAccessTokenBeforeItExpires_realDatabaseProof() throws Exception {
        // The headline Phase 7 guarantee: "a compromised access token can be revoked without
        // waiting out its expiry." The token below stays cryptographically valid and unexpired
        // for the whole test â€” only the session behind it changes.
        TenantEntity tenant = persistTenant();
        UserEntity   user   = persistUser(tenant);
        String       token  = tokenFor(user.getId(), tenant.getId(), Set.of(UserRole.USER));

        mockMvc.perform(get("/api/v1/conversations").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/auth/logout").header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/conversations").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void loginThenRefresh_rotatesTheSecretAndKeepsTheCallerAuthenticated_realDatabaseProof() throws Exception {
        TenantEntity tenant = persistTenant();
        String email = "refresh-user@example.com";

        mockMvc.perform(post("/api/v1/admin/bootstrap")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"%s","email":"%s","password":"bootstrap-pass"}
                                """.formatted(tenant.getId(), email)))
                .andExpect(status().isCreated());

        String loginBody = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"%s","email":"%s","password":"bootstrap-pass"}
                                """.formatted(tenant.getId(), email)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String firstRefresh = objectMapper.readTree(loginBody).get("refreshToken").asText();
        assertThat(firstRefresh).isNotBlank();

        String refreshBody = mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"refreshToken":"%s"}
                                """.formatted(firstRefresh)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String secondRefresh = objectMapper.readTree(refreshBody).get("refreshToken").asText();
        String newAccess     = objectMapper.readTree(refreshBody).get("accessToken").asText();

        assertThat(secondRefresh).isNotBlank().isNotEqualTo(firstRefresh);

        mockMvc.perform(get("/api/v1/conversations").header("Authorization", "Bearer " + newAccess))
                .andExpect(status().isOk());

        // The rotated-away secret is single-use and must not work a second time.
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"refreshToken":"%s"}
                                """.formatted(firstRefresh)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void replayingARotatedRefreshToken_revokesEverySessionTheUserHolds_realDatabaseProof() throws Exception {
        TenantEntity tenant = persistTenant();
        String email = "reuse-user@example.com";

        mockMvc.perform(post("/api/v1/admin/bootstrap")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"%s","email":"%s","password":"bootstrap-pass"}
                                """.formatted(tenant.getId(), email)))
                .andExpect(status().isCreated());

        String loginBody = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"%s","email":"%s","password":"bootstrap-pass"}
                                """.formatted(tenant.getId(), email)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String stolenRefresh = objectMapper.readTree(loginBody).get("refreshToken").asText();

        String rotatedBody = mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"refreshToken":"%s"}
                                """.formatted(stolenRefresh)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String legitimateAccess = objectMapper.readTree(rotatedBody).get("accessToken").asText();

        mockMvc.perform(get("/api/v1/conversations").header("Authorization", "Bearer " + legitimateAccess))
                .andExpect(status().isOk());

        // An attacker replays the secret the legitimate client already rotated away.
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"refreshToken":"%s"}
                                """.formatted(stolenRefresh)))
                .andExpect(status().isUnauthorized());

        // Reuse detection ends every session for that user, including the legitimate client's â€”
        // deliberately disruptive, because at this point one of the two holders is an attacker and
        // the system cannot tell which.
        mockMvc.perform(get("/api/v1/conversations").header("Authorization", "Bearer " + legitimateAccess))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void deactivateUser_immediatelyRevokesAccessAndRefreshTokens_realDatabaseProof() throws Exception {
        TenantEntity tenant = persistTenant();
        String adminEmail = "admin-deact@example.com";
        String userEmail  = "target-deact@example.com";

        mockMvc.perform(post("/api/v1/admin/bootstrap")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"%s","email":"%s","password":"bootstrap-pass"}
                                """.formatted(tenant.getId(), adminEmail)))
                .andExpect(status().isCreated());

        String adminLogin = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"%s","email":"%s","password":"bootstrap-pass"}
                                """.formatted(tenant.getId(), adminEmail)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String adminAccess = objectMapper.readTree(adminLogin).get("accessToken").asText();

        String createdUserBody = mockMvc.perform(post("/api/v1/admin/users")
                        .header("Authorization", "Bearer " + adminAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"user-secret-123","roles":["USER"]}
                                """.formatted(userEmail)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String targetUserId = objectMapper.readTree(createdUserBody).get("id").asText();

        String userLogin = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"%s","email":"%s","password":"user-secret-123"}
                                """.formatted(tenant.getId(), userEmail)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String userAccess  = objectMapper.readTree(userLogin).get("accessToken").asText();
        String userRefresh = objectMapper.readTree(userLogin).get("refreshToken").asText();

        mockMvc.perform(get("/api/v1/conversations").header("Authorization", "Bearer " + userAccess))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/admin/users/{userId}/deactivate", targetUserId)
                        .header("Authorization", "Bearer " + adminAccess))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false));

        // Existing access token and refresh token are both rejected immediately.
        mockMvc.perform(get("/api/v1/conversations").header("Authorization", "Bearer " + userAccess))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"refreshToken":"%s"}
                                """.formatted(userRefresh)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void auditLogs_recordAuthAndAdminOperations_realDatabaseProof() throws Exception {
        TenantEntity tenant = persistTenant();
        String adminEmail = "audit-admin@example.com";

        mockMvc.perform(post("/api/v1/admin/bootstrap")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"%s","email":"%s","password":"bootstrap-pass"}
                                """.formatted(tenant.getId(), adminEmail)))
                .andExpect(status().isCreated());

        // Wrong password -> LOGIN_FAILURE
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"%s","email":"%s","password":"wrong-password"}
                                """.formatted(tenant.getId(), adminEmail)))
                .andExpect(status().isUnauthorized());

        // Correct password -> LOGIN_SUCCESS
        String loginBody = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"%s","email":"%s","password":"bootstrap-pass"}
                                """.formatted(tenant.getId(), adminEmail)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String adminAccess = objectMapper.readTree(loginBody).get("accessToken").asText();

        String createdBody = mockMvc.perform(post("/api/v1/admin/users")
                        .header("Authorization", "Bearer " + adminAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"audit-user@example.com","password":"user-secret-123","roles":["USER"]}
                                """))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String targetUserId = objectMapper.readTree(createdBody).get("id").asText();

        mockMvc.perform(post("/api/v1/admin/users/{userId}/deactivate", targetUserId)
                        .header("Authorization", "Bearer " + adminAccess))
                .andExpect(status().isOk());

        List<AuditLog> logs = auditLogRepository
                .findByTenantId(TenantId.of(tenant.getId()), PageRequest.of(0, 50))
                .content();

        assertThat(logs).extracting(AuditLog::action)
                .contains("TENANT_BOOTSTRAPPED", "LOGIN_FAILURE", "LOGIN_SUCCESS", "USER_CREATED", "USER_DEACTIVATED");
        assertThat(logs).noneMatch(entry ->
                entry.details() != null && entry.details().toString().contains("bootstrap-pass"));
    }

    @Test
    void emailNormalization_enforcesCaseInsensitiveUniquenessAndLogin_realDatabaseProof() throws Exception {
        TenantEntity tenant = persistTenant();

        mockMvc.perform(post("/api/v1/admin/bootstrap")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"%s","email":"  Admin.User@Example.COM  ","password":"bootstrap-pass"}
                                """.formatted(tenant.getId())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").value("admin.user@example.com"));

        // Login with different casing and surrounding whitespace succeeds
        String loginBody = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantId":"%s","email":"ADMIN.USER@example.com","password":"bootstrap-pass"}
                                """.formatted(tenant.getId())))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String adminAccess = objectMapper.readTree(loginBody).get("accessToken").asText();

        // Registering the same email with different casing in the same tenant is rejected (409 Conflict)
        mockMvc.perform(post("/api/v1/admin/users")
                        .header("Authorization", "Bearer " + adminAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"Admin.User@example.com","password":"user-secret-123","roles":["USER"]}
                                """))
                .andExpect(status().isConflict());
    }

    @Test
    void crossTenantIsolation_preventsReadingSearchingAndDeletingOtherTenantsResources_realDatabaseProof() throws Exception {
        TenantEntity tenant1 = persistTenant();
        TenantEntity tenant2 = persistTenant();
        UserEntity   user1   = persistUser(tenant1);
        UserEntity   user2   = persistUser(tenant2);

        DocumentEntity doc2 = persistDocument(tenant2, user2, "PUBLIC");
        persistChunk(doc2, tenant2, "quantumuniquetenanttwo only in tenant two");

        String token1 = tokenFor(user1.getId(), tenant1.getId(), Set.of(UserRole.ADMIN));
        String token2 = tokenFor(user2.getId(), tenant2.getId(), Set.of(UserRole.ADMIN));

        // Tenant 2 creates a conversation
        MvcResult convCreate = mockMvc.perform(post("/api/v1/conversations")
                        .header("Authorization", "Bearer " + token2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"Tenant 2 private"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        UUID tenant2ConvId = UUID.fromString(
                objectMapper.readTree(convCreate.getResponse().getContentAsString()).get("id").asText());

        // Tenant 1 cannot read or delete Tenant 2's document (returns 404, row remains intact)
        mockMvc.perform(get("/api/v1/documents/{id}", doc2.getId())
                        .header("Authorization", "Bearer " + token1))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/v1/documents/{id}", doc2.getId())
                        .header("Authorization", "Bearer " + token1))
                .andExpect(status().isNotFound());
        assertThat(documentJpaRepository.findById(doc2.getId())).isPresent();

        // Tenant 1 cannot read or delete Tenant 2's conversation
        mockMvc.perform(get("/api/v1/conversations/{id}", tenant2ConvId)
                        .header("Authorization", "Bearer " + token1))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/v1/conversations/{id}", tenant2ConvId)
                        .header("Authorization", "Bearer " + token1))
                .andExpect(status().isNotFound());

        // Tenant 1 BM25 search cannot retrieve Tenant 2's chunks; Tenant 2 can
        RetrievalResult t1Search = tsRankRetrievalPort.retrieve(
                "quantumuniquetenanttwo", TenantId.of(tenant1.getId()), MetadataFilter.NONE, RetrievalOptions.DEFAULT);
        RetrievalResult t2Search = tsRankRetrievalPort.retrieve(
                "quantumuniquetenanttwo", TenantId.of(tenant2.getId()), MetadataFilter.NONE, RetrievalOptions.DEFAULT);

        assertThat(t1Search.items()).isEmpty();
        assertThat(t2Search.items()).hasSize(1);
    }
}
