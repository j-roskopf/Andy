package app.andy.service

import app.andy.model.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val BrowserUnavailable = "This host-only feature is unavailable in Andy Web."
private fun unavailable() = CommandResult.failure(BrowserUnavailable)

object UnavailableAvdService : AvdService {
    override suspend fun listSystemImages() = emptyList<SystemImage>()
    override suspend fun listProfiles() = emptyList<AvdProfile>()
    override suspend fun listVirtualDevices() = emptyList<VirtualDevice>()
    override suspend fun createVirtualDevice(name: String, profileId: String, systemImagePackage: String) = unavailable()
    override suspend fun createVirtualDevice(config: AvdCreationConfig) = unavailable()
    override suspend fun startVirtualDevice(name: String) = unavailable()
    override suspend fun coldBootVirtualDevice(name: String) = unavailable()
    override suspend fun stopVirtualDevice(name: String) = unavailable()
    override suspend fun wipeVirtualDevice(name: String) = unavailable()
    override suspend fun deleteVirtualDevice(name: String) = unavailable()
    override suspend fun cloneVirtualDevice(sourceName: String, newName: String) = unavailable()
    override suspend fun installSystemImage(packageId: String) = unavailable()
    override suspend fun uninstallSystemImage(packageId: String) = unavailable()
    override suspend fun listSnapshots(avdName: String) = emptyList<EmulatorSnapshot>()
    override suspend fun saveSnapshot(avdName: String, snapshotName: String) = unavailable()
    override suspend fun restoreSnapshot(avdName: String, snapshotName: String) = unavailable()
    override suspend fun deleteSnapshot(avdName: String, snapshotName: String) = unavailable()
    override suspend fun renameSnapshot(avdName: String, oldName: String, newName: String) = unavailable()
}

object UnavailableIosDeviceService : IosDeviceService {
    override suspend fun listTargets() = emptyList<IosTarget>()
    override suspend fun boot(udid: String) = unavailable()
    override suspend fun shutdown(udid: String) = unavailable()
    override suspend fun openInSimulatorApp(udid: String) = unavailable()
    override suspend fun iosSimAvailable() = false
    override suspend fun iosSimDiagnostic() = BrowserUnavailable
}

object UnavailableLogcatService : LogcatService {
    override fun stream(serial: String, filter: LogcatFilter): Flow<List<LogcatEntry>> = flowOf(emptyList())
    override suspend fun snapshot(serial: String, filter: LogcatFilter, limit: Int) = emptyList<LogcatEntry>()
    override suspend fun clear(serial: String) = Unit
}

object UnavailableIntentService : IntentService {
    override fun buildCommand(draft: IntentDraft) = emptyList<String>()
    override suspend fun send(serial: String, draft: IntentDraft) = unavailable()
}

object UnavailableAppService : AppService {
    override suspend fun listApps(serial: String) = emptyList<AndroidApp>()
    override suspend fun focusedPackage(serial: String): String? = null
    override suspend fun getAppDetails(serial: String, packageName: String) = AndroidAppDetails()
    override suspend fun launch(serial: String, packageName: String) = unavailable()
    override suspend fun launchActivity(serial: String, packageName: String, activityName: String) = unavailable()
    override suspend fun stop(serial: String, packageName: String) = unavailable()
    override suspend fun clearData(serial: String, packageName: String) = unavailable()
    override suspend fun resetPermissions(serial: String, packageName: String) = unavailable()
    override suspend fun uninstall(serial: String, packageName: String) = unavailable()
    override suspend fun install(serial: String, apkPath: String, replace: Boolean) = unavailable()
    override suspend fun listPermissions(serial: String, packageName: String) = emptyList<AndroidPermission>()
    override suspend fun listActivities(serial: String, packageName: String) = emptyList<AndroidActivity>()
    override suspend fun getIcon(serial: String, packageName: String): ByteArray? = null
}

object UnavailableFileService : FileService {
    override suspend fun list(serial: String, path: String) = emptyList<DeviceFile>()
    override suspend fun pull(serial: String, remotePath: String, localPath: String) = unavailable()
    override suspend fun push(serial: String, localPath: String, remotePath: String) = unavailable()
    override suspend fun delete(serial: String, remotePath: String) = unavailable()
}

object UnavailableHostFileService : HostFileService {
    override suspend fun list(path: String) = emptyList<HostFileEntry>()
    override suspend fun read(path: String): HostFileDocument = error(BrowserUnavailable)
    override suspend fun save(path: String, content: String, expectedModifiedMillis: Long): HostFileSaveResult =
        HostFileSaveResult.Failed(BrowserUnavailable)
    override suspend fun indexStatus(root: String) = HostIndexStatus(root, 0, 0, false, BrowserUnavailable, 0)
    override fun indexRoot(root: String) = flowOf(HostIndexStatus(root, 0, 0, false, BrowserUnavailable, 0))
    override suspend fun search(query: String, mode: HostSearchMode, roots: List<String>, limit: Int) = emptyList<HostSearchResult>()
    override suspend fun inspect(path: String) = HostFileInspection.Missing
    override suspend fun revealInFileManager(path: String) = unavailable()
}

object UnavailableProxyService : ProxyService {
    override val exchanges = flowOf(emptyList<NetworkExchange>())
    override val status = flowOf("Unavailable in Andy Web")
    override val warnings = flowOf(emptyList<ProxyWarning>())
    override val clientConnectionCount = flowOf(0)
    override suspend fun detectMitmproxy() = unavailable()
    override suspend fun ensureCertificateAuthority() = unavailable()
    override suspend fun certificateAuthorityPath() = ""
    override suspend fun start(port: Int, rules: List<ProxyRule>, options: ProxyStartOptions) = unavailable()
    override suspend fun updateRules(rules: List<ProxyRule>) = unavailable()
    override suspend fun clearTraffic() = unavailable()
    override suspend fun stop() = unavailable()
    override suspend fun resolveDeviceProxyHost(serial: String) = ""
    override suspend fun configureDeviceProxy(serial: String, host: String, port: Int) = unavailable()
    override suspend fun clearDeviceProxy(serial: String) = unavailable()
    override suspend fun diagnoseDeviceProxyRoute(serial: String, host: String, port: Int): NetworkRouteDiagnostics = error(BrowserUnavailable)
    override suspend fun openVpnSettings(serial: String) = unavailable()
    override suspend fun prepareUserCertificateInstall(serial: String) = unavailable()
    override suspend fun installSystemCertificateAuthority(serial: String) = unavailable()
    override suspend fun activatePersistedCertificateAuthority(serial: String) = unavailable()
    override suspend fun isCertificateInstalled(serial: String) = false
    override suspend fun isDeviceProxyConfigured(serial: String, host: String, port: Int) = false
}

object UnavailableMetricsService : MetricsService {
    override fun stream(serial: String, packageName: String?): Flow<PerformanceSample> = emptyFlow()
}

object UnavailableCrashInspectorService : CrashInspectorService {
    override suspend fun listCrashes(serial: String) = emptyList<CrashRecord>()
    override suspend fun loadCrash(serial: String, id: String) = ""
    override suspend fun exportCrash(serial: String, id: String, localPath: String) = unavailable()
}

object UnavailableHeapDumpService : HeapDumpService {
    override suspend fun capture(serial: String, packageName: String, localPath: String) =
        Result.failure<HeapDumpInfo>(Exception(BrowserUnavailable))
    override suspend fun listCaptures() = emptyList<HeapDumpInfo>()
    override suspend fun deleteCapture(id: String) = false
    override suspend fun revealCapture(id: String) = unavailable()
}

object UnavailableAccessibilityService : AccessibilityService {
    override suspend fun dump(serial: String): AccessibilityNode? = null
}

object UnavailableViewHierarchyService : ViewHierarchyService {
    override suspend fun capture(serial: String, options: HierarchyOptions) =
        Result.failure<HierarchySnapshot>(Exception(BrowserUnavailable))
}

object UnavailableBugService : BugService {
    override val status = flowOf(BugCaptureStatus(message = "Browser capture ready"))
    override suspend fun startCapture(serial: String, device: AndroidDevice?) = Unit
    override suspend fun stopCapture() = Unit
    override suspend fun beginRecording() = Unit
    override fun recordAction(kind: String, label: String, detail: String?) = Unit
    override fun recordScreenshot(pngBytes: ByteArray, label: String, detail: String?) = Unit
    override suspend fun loadBugTimeline(id: String): InvestigationTimeline? = null
    override suspend fun saveBug(draft: BugCaptureDraft, device: AndroidDevice?): BugReport = error(BrowserUnavailable)
    override suspend fun saveRecording(device: AndroidDevice?): BugReport = error(BrowserUnavailable)
    override suspend fun listBugs() = emptyList<BugReport>()
    override suspend fun listRecordings() = emptyList<BugReport>()
    override suspend fun loadBug(id: String): BugReport? = null
    override suspend fun loadBugLog(id: String) = ""
    override suspend fun deleteBug(id: String) = false
    override suspend fun exportBug(id: String): String? = null
    override fun playbackFrames(id: String, startFrameIndex: Int): Flow<MirrorFrame> = emptyFlow()
    override suspend fun bugVideoFrameCount(id: String) = 0
    override suspend fun loadBugVideoFrame(id: String, frameIndex: Int): MirrorFrame? = null
}

object UnavailableArtifactService : ArtifactService {
    override suspend fun saveScreenshot(serial: String, suggestedName: String) = unavailable()
    override suspend fun saveBugReport(serial: String, suggestedName: String) = unavailable()
}

object UnavailableProjectArtifactCatalogService : ProjectArtifactCatalogService {
    override val entries = MutableStateFlow<List<ProjectCatalogEntry>>(emptyList())
    override suspend fun refresh() = Unit
    override fun entriesFor(projectId: String?) = emptyList<ProjectCatalogEntry>()
    override suspend fun upload(projectId: String, paths: List<String>) = unavailable()
    override suspend fun pin(entryId: String) = unavailable()
    override suspend fun unpin(entryId: String) = unavailable()
    override suspend fun remove(entryId: String) = unavailable()
    override suspend fun assignToProject(entryId: String, projectId: String) = unavailable()
    override suspend fun reveal(entryId: String) = unavailable()
    override suspend fun absolutePath(entryId: String) = null
    override suspend fun readTextPreview(entryId: String, maxChars: Int) = null
}

object UnavailableRecordingExportService : RecordingExportService {
    override suspend fun export(request: RecordingExportRequest, localPath: String) =
        Result.failure<ExportedClip>(Exception(BrowserUnavailable))
}

object UnavailableTracingService : TracingService {
    override val status = MutableStateFlow(TraceRecordingStatus())
    override val recordings = MutableStateFlow(emptyList<TraceRecording>())
    override suspend fun checkSupport(serial: String) = unavailable()
    override suspend fun start(serial: String, configTextProto: String, name: String, presetId: String?) = unavailable()
    override suspend fun stop() = unavailable()
    override suspend fun refreshRecordings() = Unit
    override suspend fun deleteRecording(id: String) = false
    override suspend fun revealRecording(id: String) = unavailable()
    override suspend fun importConfig(sourcePath: String) = unavailable()
    override suspend fun listUserConfigs() = emptyList<TraceUserConfig>()
    override suspend fun loadUserConfig(id: String): String? = null
    override suspend fun saveUserConfig(name: String, content: String) = unavailable()
    override suspend fun deleteUserConfig(id: String) = false
    override suspend fun retryPull() = unavailable()
}

object UnavailableTraceViewerService : TraceViewerService {
    override suspend fun openExternally(traceId: String) = unavailable()
    override fun shutdown() = Unit
}

object UnavailableSharedPrefsService : SharedPrefsService {
    override suspend fun listFiles(serial: String, packageName: String) = Result.failure<List<String>>(Exception(BrowserUnavailable))
    override suspend fun read(serial: String, packageName: String, fileName: String) = Result.failure<List<PrefEntry>>(Exception(BrowserUnavailable))
    override suspend fun upsert(serial: String, packageName: String, fileName: String, entry: PrefEntry) = unavailable()
    override suspend fun delete(serial: String, packageName: String, fileName: String, key: String) = unavailable()
}

object UnavailableAppDatabaseService : AppDatabaseService {
    override suspend fun listDatabases(serial: String, packageName: String) = Result.failure<List<AppDatabaseInfo>>(Exception(BrowserUnavailable))
    override suspend fun listTables(serial: String, packageName: String, dbName: String) = Result.failure<List<String>>(Exception(BrowserUnavailable))
    override suspend fun tableRowCounts(
        serial: String,
        packageName: String,
        dbName: String,
        tables: List<String>,
    ) = Result.failure<Map<String, Long>>(Exception(BrowserUnavailable))
    override suspend fun tableInfo(serial: String, packageName: String, dbName: String, tableName: String) =
        Result.failure<DbTableInfo>(Exception(BrowserUnavailable))
    override suspend fun browseTable(
        serial: String,
        packageName: String,
        dbName: String,
        tableName: String,
        limit: Int,
        offset: Int,
    ) = Result.failure<DbQueryResult>(Exception(BrowserUnavailable))
    override suspend fun query(serial: String, packageName: String, dbName: String, sql: String, limit: Int) =
        Result.failure<DbQueryResult>(Exception(BrowserUnavailable))
    override suspend fun updateCell(
        serial: String,
        packageName: String,
        dbName: String,
        tableName: String,
        column: String,
        newValue: String?,
        rowId: Long?,
        primaryKeyColumn: String?,
        primaryKeyValue: String?,
    ) = unavailable()
    override suspend fun pullToHost(serial: String, packageName: String, dbName: String, localPath: String) = unavailable()
    override suspend fun listSavedQueries(packageName: String) = emptyList<SavedSqlQuery>()
    override suspend fun saveQuery(packageName: String, name: String, sql: String) = unavailable()
    override suspend fun deleteQuery(packageName: String, id: String) = false
}

class InMemoryWorkspaceStore(initial: WorkspaceState = WorkspaceState()) : WorkspaceStore {
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(initial)
    override val state: StateFlow<WorkspaceState> = mutableState
    override suspend fun load() = mutableState.value
    override suspend fun save(state: WorkspaceState) {
        mutex.withLock { mutableState.value = state }
    }
    override suspend fun update(transform: (WorkspaceState) -> WorkspaceState): WorkspaceState =
        mutex.withLock {
            val next = transform(mutableState.value)
            mutableState.value = next
            next
        }
}

object EmptyActionConfigStore : ActionConfigStore {
    override suspend fun load() = ActionsConfig()
    override suspend fun save(config: ActionsConfig) = Unit
}

object UnavailableUpdateService : AppUpdateService {
    override val state = MutableStateFlow<AppUpdateState>(AppUpdateState.Current)
    override val pendingInstallConfirmation = MutableStateFlow<AvailableUpdate?>(null)
    override suspend fun checkForUpdates(onFailure: (Throwable) -> Unit) = Unit
    override suspend fun installAvailableUpdate(onMessage: (String) -> Unit) = Unit
    override fun respondToInstallConfirmation(install: Boolean) = Unit
}

object UnavailableEmulatorControls : EmulatorControls {
    override suspend fun sendGeoFix(serial: String, fix: GeoFix) = unavailable()
    override suspend fun setSensor(serial: String, sensor: EmulatorSensor, values: List<Float>) = unavailable()
    override suspend fun setBatteryLevel(serial: String, percent: Int) = unavailable()
    override suspend fun setBatteryCharging(serial: String, charging: Boolean) = unavailable()
    override suspend fun setBatteryHealth(serial: String, health: BatteryHealth) = unavailable()
    override suspend fun resetBattery(serial: String) = unavailable()
    override suspend fun setThermalStatus(serial: String, status: Int) = unavailable()
    override suspend fun simulateIncomingCall(serial: String, number: String) = unavailable()
    override suspend fun sendSms(serial: String, number: String, message: String) = unavailable()
    override suspend fun setNetworkType(serial: String, type: GsmDataType) = unavailable()
    override suspend fun setDeviceLocale(serial: String, tag: String, allowFrameworkRestart: Boolean) =
        LocaleChangeResult(unavailable(), LocaleMethod.CmdLocale)
}

object UnavailableMcpService : McpServerService {
    override val status = flowOf("Unavailable in Andy Web")
    override val running = flowOf(false)
    override suspend fun start(port: Int) = unavailable()
    override suspend fun stop() = unavailable()
    override fun getSnippet(clientName: String, port: Int) = ""
    override fun getClients() = emptyList<String>()
    override fun isAutoWriteSupported(clientName: String) = false
    override fun writeConfig(clientName: String, port: Int) = false
    override fun getToolNames() = emptyList<String>()
}

object UnavailableActionRunService : ActionRunService {
    override val running: StateFlow<List<RunningAction>> = MutableStateFlow(emptyList())
    override fun openShell(project: ActionProject, cwdOverride: String?) = ""
    override fun run(project: ActionProject, action: ProjectAction, cwdOverride: String?) = ""
    override fun stop(runId: String) = Unit
    override fun clear(runId: String) = Unit
}

object UnavailablePluginService : PluginService {
    override val plugins = MutableStateFlow(emptyList<InstalledPluginInfo>())
    override val commandLogs = MutableStateFlow(emptyList<PluginCommandLog>())
    override val openPanes = MutableStateFlow(emptyList<PluginPaneSession>())
    override val paneOpenRequests = emptyFlow<PluginPaneOpenRequest>()
    override suspend fun refresh() = Unit
    override suspend fun link(path: String, enabled: Boolean): InstalledPluginInfo =
        error("Plugins require Andy Desktop with andyd running.")
    override suspend fun unlink(pluginId: String) = Unit
    override suspend fun installGithub(spec: String, ref: String?, yes: Boolean): InstalledPluginInfo =
        error("Plugins require Andy Desktop with andyd running.")
    override suspend fun uninstall(pluginIdOrSpec: String) = Unit
    override suspend fun setEnabled(pluginId: String, enabled: Boolean) = Unit
    override fun configDir(pluginId: String) = ""
    override suspend fun listActions(pluginId: String?) = emptyList<Pair<InstalledPluginInfo, PluginManifestAction>>()
    override suspend fun invokeAction(
        actionId: String,
        pluginId: String?,
        context: PluginInvocationContext,
    ): PluginCommandLog = error("Plugins require Andy Desktop with andyd running.")
    override suspend fun openPane(
        pluginId: String,
        entrypoint: String,
        placement: PluginPanePlacement?,
        context: PluginInvocationContext,
    ): PluginPaneSession = error("Plugins require Andy Desktop with andyd running.")
    override suspend fun focusPane(paneId: String): PluginPaneSession? = null
    override suspend fun closePane(paneId: String) = Unit
    override fun emitEvent(event: String, data: Map<String, String>, context: PluginInvocationContext) = Unit
    override fun runStartupHooks() = Unit
}

object UnavailableAgentRunService : AgentRunService {
    override val tasks = MutableStateFlow(emptyList<AgentTask>())
    override val cliStatuses = MutableStateFlow(emptyList<AgentCliStatus>())
    override val providerModels = MutableStateFlow(emptyMap<AgentKind, List<AgentModelOption>>())
    override val providerQuotas = MutableStateFlow(emptyMap<AgentKind, AgentProviderQuota>())
    override val quotaAccess = MutableStateFlow(AgentQuotaAccess())
    override val providerDefaults = MutableStateFlow(emptyMap<AgentKind, AgentProviderDefaults>())
    override val lastUsedAgent = MutableStateFlow<AgentKind?>(null)
    override val localModelBackends = MutableStateFlow(emptyMap<AgentKind, Boolean>())
    override suspend fun refreshProviderQuotas() = Unit
    override fun setQuotaAccess(agent: AgentKind, enabled: Boolean) = Unit
    override fun skills(agent: AgentKind, directory: String?) = MutableStateFlow(emptyList<AgentSkill>())
    override fun slashCommands(agent: AgentKind, directory: String?) = MutableStateFlow(emptyList<AgentSlashCommand>())
    override fun refreshSlashCommands(agent: AgentKind, directory: String?) = Unit
    override fun refreshSkills(agent: AgentKind, directory: String?) = Unit
    override suspend fun createAndStart(draft: AgentTaskDraft): AgentTask = error(BrowserUnavailable)
    override fun stop(taskId: String) = Unit
    override fun completeWorkflowRun(taskId: String) = Unit
    override suspend fun retry(taskId: String) = Unit
    override fun resume(
        taskId: String,
        followUp: String,
        imagePaths: List<String>,
        skills: List<AgentSkill>,
        contextBundleIds: List<String>,
        provenance: AgentContextualProvenance?,
        attachments: List<AgentAttachment>,
    ) = Unit

    override fun reattachSession(taskId: String) = Unit

    override fun canReattachSession(taskId: String): Boolean = false
    override fun isViewing(taskId: String): Boolean = false
    override fun respondToUserInput(taskId: String, requestId: String, answers: Map<String, String>) = Unit
    override fun queueFollowUp(
        taskId: String,
        followUp: String,
        imagePaths: List<String>,
        skills: List<AgentSkill>,
        contextBundleIds: List<String>,
        provenance: AgentContextualProvenance?,
        attachments: List<AgentAttachment>,
    ) = Unit
    override fun removeQueuedFollowUp(taskId: String, queueIndex: Int) = Unit
    override fun sendQueuedFollowUp(taskId: String, queueIndex: Int) = Unit
    override fun sendNextQueuedFollowUp(taskId: String) = Unit
    override fun updateGoal(taskId: String, goal: String?) = Unit
    override fun updatePlanMode(taskId: String, planMode: Boolean) = Unit
    override suspend fun delete(taskId: String, removeWorktree: Boolean, force: Boolean) = WorktreeDeleteOutcome.Deleted
    override fun markRead(taskId: String) = Unit
    override fun markUnread(taskId: String) = Unit
    override fun setChatViewing(taskId: String?, viewing: Boolean) = Unit
    override fun archive(taskId: String) = Unit
    override fun unarchive(taskId: String) = Unit
    override fun events(taskId: String) = MutableStateFlow(emptyList<AgentEvent>())
    override fun interactiveResumeCommand(taskId: String): String? = null
    override suspend fun openInTerminal(taskId: String) = unavailable()
    override suspend fun openProviderLogin(agent: AgentKind) = unavailable()
    override suspend fun openSkill(path: String) = unavailable()
    override suspend fun worktreeDiffSummary(taskId: String): String? = null
    override suspend fun changeSummary(taskId: String): AgentChangeSummary? = null
    override suspend fun fileDiff(taskId: String, relativePath: String): AgentFileDiff? = null
    override suspend fun undoFileChanges(
        taskId: String,
        batchId: String,
        groupedBatchIds: List<String>,
    ) = unavailable()
    override suspend fun undoChangeSnapshot(taskId: String, snapshot: AgentThreadChangeSnapshot) = unavailable()
    override suspend fun refreshCliStatuses() = Unit
    override suspend fun isGitRepo(dir: String) = false
    override suspend fun currentBranch(dir: String): String? = null
    override suspend fun listLocalBranches(dir: String) = emptyList<GitBranchInfo>()
    override suspend fun workingTreeStatus(dir: String): WorkingTreeStatus? = null
    override suspend fun checkoutBranch(dir: String, branch: String) = unavailable()
    override suspend fun createAndCheckoutBranch(dir: String, branch: String) = unavailable()
    override suspend fun worktreeBaseOptions(originDir: String) = emptyList<WorktreeBaseOption>()
    override suspend fun worktreeTree(originDir: String) = emptyList<WorktreeNode>()
    override fun mergeCommand(targetDir: String, branch: String) =
        "git -C '$targetDir' merge '$branch'"
    override suspend fun mergeBranch(
        targetDir: String,
        branch: String,
        sourceWorktreePath: String?,
    ): WorktreeMergeOutcome =
        WorktreeMergeOutcome.Failed("unavailable")
    override suspend fun abortMerge(targetDir: String): Result<Unit> =
        Result.failure(IllegalStateException("unavailable"))
}

object UnavailableAgentRetentionService : AgentRetentionService {
    override suspend fun runSweepNow() = RetentionSweepResult(0, 0, 0, 0)
}

object UnavailableProjectWorkflowService : ProjectWorkflowService {
    override val projects = MutableStateFlow(emptyMap<String, ProjectWorkflowState>())
    override suspend fun projectContextDir(projectId: String): String? = null
    override suspend fun ensureProject(projectId: String) = Unit
    override suspend fun updateScratchpad(projectId: String, text: String) = Unit
    override suspend fun updateProfile(projectId: String, kind: ProjectTaskKind, profile: ProjectAgentProfile) = Unit
    override suspend fun saveSpec(draft: ProjectSpecDraft): String = error(BrowserUnavailable)
    override suspend fun runSpec(taskId: String, revisionRequest: String?) = error(BrowserUnavailable)
    override suspend fun saveBuildPair(draft: ProjectBuildPairDraft): String = error(BrowserUnavailable)
    override suspend fun startBuildPair(buildTaskId: String) = Unit
    override fun pauseBuildPair(buildTaskId: String) = Unit
    override fun stopBuildPair(buildTaskId: String) = Unit
    override suspend fun resumeBuildPair(buildTaskId: String) = Unit
    override suspend fun startRecoveryFollowUp(
        buildTaskId: String,
        followUp: String,
        imagePaths: List<String>,
    ): String? = BrowserUnavailable
    override suspend fun startRecoveryReview(buildTaskId: String): String? = BrowserUnavailable
    override suspend fun deleteTask(taskId: String, cascade: Boolean) = Unit
    override suspend fun deleteProject(projectId: String) = Unit
}

object UnavailableKanbanService : KanbanService {
    override val boards = MutableStateFlow<Map<String, KanbanBoard>>(emptyMap())

    override fun addLane(projectId: String, name: String): String? = null
    override fun renameLane(projectId: String, laneId: String, name: String) = Unit
    override fun deleteLane(projectId: String, laneId: String) = Unit
    override fun moveLane(projectId: String, laneId: String, direction: KanbanLaneDirection) = Unit
    override fun setLaneRole(projectId: String, laneId: String, role: KanbanLaneRole?) = Unit
    override fun addCard(
        projectId: String,
        laneId: String,
        title: String,
        description: String,
        tags: List<String>,
        parentCardId: String?,
        swarmRunId: String?,
    ): String? = null
    override fun updateCard(projectId: String, cardId: String, title: String, description: String, tags: List<String>) = Unit
    override fun deleteCard(projectId: String, cardId: String) = Unit
    override fun moveCard(projectId: String, cardId: String, toLaneId: String, toIndex: Int) = Unit
    override fun setCardPinned(projectId: String, cardId: String, pinned: Boolean) = Unit
    override fun mirrorCardStatus(projectId: String, cardId: String, status: AgentStatus) = Unit
    override fun linkChat(projectId: String, cardId: String, chatTaskId: String) = Unit
    override fun deleteBoard(projectId: String) = Unit
}

object UnavailableDhuService : DhuService {
    private val emptyReadiness = DhuReadiness(
        hostKind = DhuHostKind.Unsupported,
        checks = listOf(
            DhuReadinessCheck(
                id = "platform",
                label = "Desktop host",
                status = DhuCheckStatus.Unsupported,
                detail = BrowserUnavailable,
                remediation = "Use Andy Desktop on macOS, Windows, or Linux.",
            ),
        ),
    )
    override val readiness = MutableStateFlow(emptyReadiness)
    override val session = MutableStateFlow<DhuSession?>(null)
    override val console = MutableStateFlow(DhuConsoleState())
    override val captureFrame = MutableStateFlow<DhuCaptureFrame?>(null)
    override suspend fun refreshReadiness(serial: String?) = emptyReadiness
    override suspend fun start(serial: String) = unavailable()
    override suspend fun stop() = Unit
    override suspend fun sendConsoleCommand(command: String) = unavailable()
    override fun openHelp() = Unit
    override fun openExternalTroubleshooting() = unavailable()
    override fun copyDiagnostics() = emptyReadiness.diagnosticsText()
}

object UnavailableDeviceService : DeviceService {
    override suspend fun discoverSdk() = SdkDiscovery(null, null, null, null, null, listOf(BrowserUnavailable))
    override suspend fun listDevices() = emptyList<AndroidDevice>()
    override suspend fun shell(serial: String, command: List<String>) = unavailable()
    override suspend fun pair(host: String, port: Int, code: String) = unavailable()
    override suspend fun connect(host: String, port: Int) = unavailable()
    override suspend fun disconnect(serial: String) = unavailable()
    override suspend fun listMdnsServices() = emptyList<MdnsService>()
    override suspend fun mdnsAvailable() = false
    override suspend fun generatePairingQr(content: String) = null
}

object UnavailableMirrorEngine : MirrorEngine {
    override val session = MutableStateFlow<MirrorSession?>(null)
    override val frames = emptyFlow<MirrorFrame>()
    override val status = flowOf("Unavailable")
    override suspend fun connect(serial: String, config: MirrorVideoConfig) = unavailable()
    override suspend fun disconnect(immediate: Boolean) = Unit
    override suspend fun restartForDisplayChange(serial: String, config: MirrorVideoConfig) = unavailable()
    override suspend fun sendInput(input: MirrorInput) = unavailable()
    override suspend fun screenshot(serial: String) = null
}

fun createUnavailableAndyServices(
    capabilities: PlatformCapabilities = PlatformCapabilities.Desktop,
): AndyServices = AndyServices(
    devices = UnavailableDeviceService,
    iosDevices = UnavailableIosDeviceService,
    avd = UnavailableAvdService,
    mirror = UnavailableMirrorEngine,
    logcat = UnavailableLogcatService,
    intents = UnavailableIntentService,
    apps = UnavailableAppService,
    files = UnavailableFileService,
    hostFiles = UnavailableHostFileService,
    proxy = UnavailableProxyService,
    metrics = UnavailableMetricsService,
    accessibility = UnavailableAccessibilityService,
    bugs = UnavailableBugService,
    artifacts = UnavailableArtifactService,
    workspaceStore = InMemoryWorkspaceStore(),
    updates = UnavailableUpdateService,
    mcp = UnavailableMcpService,
    actionConfig = EmptyActionConfigStore,
    actionRuns = UnavailableActionRunService,
    agentRuns = UnavailableAgentRunService,
    projectWorkflows = UnavailableProjectWorkflowService,
    capabilities = capabilities,
)
