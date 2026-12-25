const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated user cannot read or write any studio collection", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("projects").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("goals").doc("goal_1").set({
      userId: ALICE_UID,
      projectId: "proj_1",
      title: "Ship v1",
      status: "ACTIVE",
      progressPercent: 10,
      createdAt: new Date(Date.now() - 1000),
      updatedAt: new Date(Date.now() - 1000),
    })
  );
});

test("Owner can create and partially update profile, project, goal, task, contributor, mcpServer, change, knowledge, chat, and activity", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const now = new Date(Date.now() - 5000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Adaya Carter",
      email: "adayacarter8@gmail.com",
      syncIntervalSeconds: 60,
      requireApprovalForMerge: true,
      requireApprovalForShell: true,
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_1").set({
      userId: ALICE_UID,
      name: "Core Web App",
      description: "Live production application",
      repoOwner: "octocat",
      repoName: "hello-world",
      defaultBranch: "main",
      activeBranch: "main",
      liveUrl: "https://example.com",
      previewUrl: "https://preview.example.com",
      deploymentProvider: "VERCEL",
      deploymentProjectId: "prj_123",
      lastSyncedSha: "abc1234",
      deployedSha: "abc1234",
      buildStatus: "SUCCESS",
      mcpServerIds: ["mcp_1"],
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("goals").doc("goal_1").set({
      userId: ALICE_UID,
      projectId: "proj_1",
      title: "Add OAuth PKCE flow",
      description: "Implement secure PKCE sign-in",
      specifications: "Use S256 challenge",
      acceptanceCriteria: ["Passes integration tests"],
      status: "ACTIVE",
      progressPercent: 25,
      blockers: [],
      dependencies: [],
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("goals").doc("goal_1").update({
      progressPercent: 50,
      status: "IN_REVIEW",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("tasks").doc("task_1").set({
      userId: ALICE_UID,
      projectId: "proj_1",
      goalId: "goal_1",
      title: "Implement code verifier",
      description: "Generate cryptographic verifier",
      acceptanceCriteria: "43-128 chars",
      assignedContributorId: "contrib_1",
      assignedContributorName: "Gemini 4 Hydrogen",
      assignmentRationale: "Best performance on auth tasks",
      collaboratorIds: [],
      dependsOnTaskIds: [],
      status: "IN_PROGRESS",
      evidenceSummary: "",
      qualityRating: 0,
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("contributors").doc("contrib_1").set({
      userId: ALICE_UID,
      name: "Gemini 4 Hydrogen",
      providerType: "FIREBASE_GEMINI",
      modelId: "gemini-4-hydrogen",
      endpointUrl: "",
      discoveredTools: ["mcp_read_file"],
      tasksCompleted: 0,
      tasksSucceeded: 0,
      tasksFailed: 0,
      avgLatencyMs: 0,
      totalRatingPoints: 0,
      ratingCount: 0,
      emergentStrengths: [],
      enabled: true,
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("mcpServers").doc("mcp_1").set({
      userId: ALICE_UID,
      name: "GitHub MCP",
      endpointUrl: "https://mcp.example.com/rpc",
      transport: "STREAMABLE_HTTP",
      authHeaderName: "Authorization",
      requiresAuth: true,
      status: "ONLINE",
      protocolVersion: "2024-11-05",
      serverInfo: "GitHub MCP 1.0",
      toolsJson: "[]",
      resourcesJson: "[]",
      promptsJson: "[]",
      permissionsJson: "{}",
      lastError: "",
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("mcpServers").doc("mcp_1").collection("executions").doc("exec_1").set({
      userId: ALICE_UID,
      serverId: "mcp_1",
      toolName: "list_issues",
      requestPayload: "{}",
      responsePayload: "[]",
      errorFlag: false,
      durationMs: 120,
      actorName: "User",
      createdAt: now,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("changes").doc("chg_1").set({
      userId: ALICE_UID,
      projectId: "proj_1",
      goalId: "goal_1",
      taskId: "task_1",
      contributorId: "contrib_1",
      contributorName: "Gemini 4 Hydrogen",
      sourceType: "AI_PATCH",
      branchName: "feat/pkce",
      baseBranch: "main",
      commitSha: "",
      prNumber: 0,
      title: "Add PKCE verifier helper",
      summary: "Adds S256 verifier",
      targetFilePath: "src/auth.ts",
      diffText: "+export function pkce() {}",
      proposedContent: "export function pkce() {}",
      status: "PENDING",
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("knowledge").doc("k_1").set({
      userId: ALICE_UID,
      projectId: "proj_1",
      category: "ACCEPTED_REQUIREMENT",
      title: "Use S256 only",
      content: "Plain PKCE is disallowed",
      sourceRef: "goal_1",
      approvedRequirement: true,
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("chatSessions").doc("sess_1").set({
      userId: ALICE_UID,
      projectId: "proj_1",
      title: "Auth Design",
      collaborativeMode: false,
      selectedContributorIds: ["contrib_1"],
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("chatSessions").doc("sess_1").collection("messages").doc("msg_1").set({
      userId: ALICE_UID,
      sessionId: "sess_1",
      role: "USER",
      contributorId: "",
      contributorName: "User",
      content: "Review auth.ts",
      executionTrace: "",
      attachmentNames: [],
      createdAt: now,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("activity").doc("act_1").set({
      userId: ALICE_UID,
      projectId: "proj_1",
      actorType: "USER",
      actorId: ALICE_UID,
      actorName: "Adaya Carter",
      eventType: "GOAL_CREATED",
      title: "Created goal: Add OAuth PKCE flow",
      detail: "Goal initialized",
      evidence: "goal_1",
      requiresAttention: false,
      createdAt: now,
    })
  );
});

test("Cross-user isolation, shadow updates, @DocumentId id-field rejection, and future timestamp rejection", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 5000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_1").set({
      userId: ALICE_UID,
      name: "Alice App",
      repoOwner: "alice",
      repoName: "app",
      defaultBranch: "main",
      activeBranch: "main",
      deploymentProvider: "GITHUB_ACTIONS",
      buildStatus: "IDLE",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Cross-user read & write must fail
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_1").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("projects").get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_1").update({
      name: "Hijacked",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Shadow update with ghost field must fail
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_1").update({
      name: "Updated",
      isAdmin: true,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // @DocumentId `id` field in create payload must fail
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_2").set({
      id: "proj_2",
      userId: ALICE_UID,
      name: "Bad ID Field",
      repoOwner: "alice",
      repoName: "app",
      defaultBranch: "main",
      activeBranch: "main",
      deploymentProvider: "GITHUB_ACTIONS",
      buildStatus: "IDLE",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Future timestamp must fail
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_3").set({
      userId: ALICE_UID,
      name: "Future TS",
      repoOwner: "alice",
      repoName: "app",
      defaultBranch: "main",
      activeBranch: "main",
      deploymentProvider: "GITHUB_ACTIONS",
      buildStatus: "IDLE",
      createdAt: new Date(Date.now() + 60000),
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  // Immutable createdAt mutation must fail
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_1").update({
      createdAt: new Date(Date.now() - 1000),
      updatedAt: new Date(Date.now() - 1000),
    })
  );
});

test("Expanded orchestration governance, failure attribution, verification, and conflict fields enforce strict validation", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const now = new Date(Date.now() - 5000);

  // Valid expanded profile with background orchestration & autonomy controls
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Adaya Carter",
      email: "adayacarter8@gmail.com",
      syncIntervalSeconds: 30,
      requireApprovalForMerge: true,
      requireApprovalForShell: true,
      autoSyncEnabled: true,
      autoAdvanceTasksEnabled: true,
      maxAutoTasksPerCycle: 3,
      backgroundPaused: false,
      lastBackgroundLeaseAtMs: Date.now() - 1000,
      activeLeaseWorkerId: "worker_1",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Out-of-bounds maxAutoTasksPerCycle (> 10) must fail
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      maxAutoTasksPerCycle: 50,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Expanded task & failure attribution + verification status
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("tasks").doc("task_ext").set({
      userId: ALICE_UID,
      projectId: "proj_1",
      goalId: "goal_1",
      title: "Verify API contract",
      description: "Validate response schema",
      acceptanceCriteria: "Tests green",
      assignedContributorId: "contrib_ext",
      assignedContributorName: "External CLI Agent",
      assignmentRationale: "Specializes in contract tests",
      collaboratorIds: [],
      dependsOnTaskIds: [],
      status: "BLOCKED",
      evidenceSummary: "Missing token",
      qualityRating: 0,
      lastFailureCause: "MISSING_CREDENTIALS",
      verificationStatus: "FAILED",
      estimatedTokens: 1420,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Invalid failure cause enum must fail
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("tasks").doc("task_ext").update({
      lastFailureCause: "MADE_UP_CAUSE",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Expanded contributor telemetry + MCP_AGENT type
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("contributors").doc("contrib_ext").set({
      userId: ALICE_UID,
      name: "External CLI Agent",
      providerType: "MCP_AGENT",
      modelId: "agent-cli-v2",
      modelVersion: "2.1.0",
      endpointUrl: "http://127.0.0.1:9000/mcp",
      discoveredTools: ["studio_submit_contribution"],
      supportedModalities: ["code", "shell"],
      tasksCompleted: 3,
      tasksSucceeded: 2,
      tasksFailed: 1,
      avgLatencyMs: 850,
      totalRatingPoints: 14,
      ratingCount: 3,
      emergentStrengths: ["Integration tests"],
      collaboratedWithIds: ["contrib_1"],
      totalTokensUsed: 4800,
      testPassCount: 2,
      testFailCount: 0,
      externalFailureCount: 1,
      enabled: true,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Expanded change provenance & conflict tracking
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("changes").doc("chg_ext").set({
      userId: ALICE_UID,
      projectId: "proj_1",
      goalId: "goal_1",
      taskId: "task_ext",
      contributorId: "contrib_ext",
      contributorName: "External CLI Agent",
      sourceType: "AI_PATCH",
      sourceEnvironment: "EXTERNAL_AGENT",
      branchName: "ext/api-contract",
      baseBranch: "main",
      baseCommitSha: "abc1234",
      commitSha: "",
      prNumber: 0,
      title: "Fix schema check",
      summary: "Submitted over Studio MCP Server",
      targetFilePath: "src/schema.ts",
      diffText: "+export const ok = true;",
      proposedContent: "export const ok = true;",
      testResultSummary: "PASS: 4 assertions",
      conflictFlag: true,
      conflictDetail: "Base SHA differs from active HEAD def5678",
      status: "PENDING",
      createdAt: now,
      updatedAt: now,
    })
  );
});
