package com.fourthward.game.core

import kotlin.math.*

data class World4(val boxes: List<Box4>, val spheres: List<Sphere4>)
data class MotionResult(val changed: Boolean, val blocked: Boolean, val completed: Boolean)

/** Player-centered affine sections with one angle and collision-checked locomotion. */
class FourthwardGame(
    private val levels: List<TutorialLevel> = TutorialLevels.all(),
    val progress: LevelProgress = LevelProgress.forLevels(levels),
    private val onProgressChanged: (LevelProgress) -> Unit = {},
) {
    var levelIndex: Int = 0; private set
    val level: TutorialLevel get() = levels[levelIndex]
    val totalLevels: Int get() = levels.size
    private var foldWorld: World4? = null
    val world: World4 get() = stoneRun?.world ?: foldWorld ?: level.world
    private val catalog by lazy { LevelCatalog(levels) }
    val nextLevelIndex: Int? get() = catalog.nextInRoute(levelIndex)
    val nextLevelUnlocked: Boolean get() = nextLevelIndex?.let(progress::isUnlocked) == true
    val tutorialRouteComplete: Boolean get() = catalog.tutorialIndices.isNotEmpty() &&
        catalog.tutorialIndices.all(progress::isCompleted)
    var stoneRun: StoneRun? = null
        private set
    var foldRun: FoldExploration? = null
        private set
    val activeFoldPort: String get() = foldRun?.port.orEmpty()
    fun foldPort(id: String): String = foldRun?.portAt(id).orEmpty()
    val locomotionLocked: Boolean get() = level.geometryTopic != null
    var frame: SliceFrame = SliceFrame(); private set
    val rotationDegrees: Double get() = Math.toDegrees(frame.angleRadians)
    var trackedHead: Vec3 = Vec3(0.0, 1.65, 0.0); private set
    var completed: Boolean = false; private set
    var lastMotionBlocked: Boolean = false; private set
    var physicalContact: Boolean = false; private set
    var observationStep: Int = 0; private set
    val observationCount: Int get() = level.geometryTopic?.let { GeometryExhibits.observations(it).size } ?: 0
    val observationsComplete: Boolean get() = observationStep >= observationCount
    val observationInstruction: String? get() = level.geometryTopic?.let {
        if (observationsComplete) "三个方向观察完成，已通过本关。"
        else GeometryExhibits.observations(it)[observationStep].instruction
    }
    val observationHint: String? get() = level.geometryTopic?.let {
        when {
            observationsComplete -> if (nextLevelUnlocked) "按 N 进入下一课，或按 T 重新观察本关。"
                else "本课完成。按 N 返回关卡路线，或按 T 重新观察。"
            else -> GeometryExhibits.observations(it)[observationStep].hint
        }
    }
    private var observationHoldSeconds = 0.0
    private val checkpointIds = linkedSetOf<String>()
    val completedCheckpointIds: Set<String> get() = checkpointIds.toSet()
    val hasCheckpoint: Boolean get() = checkpointPose != null
    val checkpointTitle: String? get() = checkpointPose?.title
    val goalReady: Boolean get() = foldRun?.let { it.matches(it.puzzle.target) }
        ?: level.expedition?.checkpoints?.all { it.id in checkpointIds } ?: true
    var hintTier: Int = 0; private set
    var missionRevision: Int = 0; private set
    val missionInstruction: String? get() = stoneRun?.let { it.contact ?: it.course.arrival } ?: foldRun?.let(FoldGuidance::instruction) ?: currentMissionStage()?.instruction
    val missionHint: String? get() = stoneRun?.hint(hintTier, playerFootWorld(), frame)
        ?: currentMissionStage()?.hints?.getOrNull(hintTier - 1)
    private data class CheckpointPose(val title: String, val feet: Vec4, val angle: Double)
    private var checkpointPose: CheckpointPose? = null
    val playerRadius = 0.22
    val playerHeight = 1.7
    val playerHeadRadius = 0.12
    // Rejected raw vertical motion moves the rendered frame, but must not drag the feet
    // through the opposite wall. Feet counter this correction in local tracking coordinates.
    private var physicalVerticalCorrection = 0.0
    private var hasTrackingSample = false
    private var observationEyeHeight = trackedHead.y
    private var sectionCache: SectionCache? = null

    init {
        require(levels.isNotEmpty())
        restartLevel()
    }

    /** The virtual head point. Geometry studies preserve its entry height and spawn position. */
    fun playerWorld(localHead: Vec3 = trackedHead): Vec4 = frame.world(localHead)
    fun playerFootWorld(): Vec4 = if (locomotionLocked) level.start else frame.world(feet(trackedHead))
    fun sections(): List<BoxSection> = world.boxes.mapNotNull { SliceGeometry.sliceBox(it, frame) }
    internal fun renderSections(): List<BoxSection> = sectionsFor(frame).all
    fun visibleSpheres(): List<SphereSection> = world.spheres
        .filter { !locomotionLocked || it.id != level.goal.id }
        .mapNotNull { SliceGeometry.sliceSphere(it, frame) }

    /** A stone occupies its moving 4D volume. Changing slices never advances the slide. */
    fun advanceStones(seconds: Double, active: Boolean = true): Boolean {
        if (!active || completed || stoneRun?.advance(seconds) != true) return false
        sectionCache = null
        return true
    }

    private fun pushAtContact(from: Vec3, to: Vec3): Boolean {
        val run = stoneRun ?: return false
        if (completed || !run.contact(frame.world(from), frame.world(to), playerRadius)) return false
        missionRevision++
        hintTier = 0
        return true
    }

    /** Observation advances only on deliberate active-frame holds, never rotation substeps. */
    fun tickObservation(dt: Double, active: Boolean = true): Boolean {
        val topic = level.geometryTopic ?: return false
        if (observationsComplete || completed) return false
        if (!active || !dt.isFinite() || dt <= 0.0 ||
            !GeometryExhibits.matches(topic, observationStep, world, frame, playerFootWorld(), level.start)) {
            observationHoldSeconds = 0.0
            return false
        }
        observationHoldSeconds += dt.coerceAtMost(.1)
        if (observationHoldSeconds + 1e-9 < .8) return false
        observationStep++
        observationHoldSeconds = 0.0
        checkCompletion()
        return true
    }

    fun rotate(deltaRadians: Double): Boolean {
        require(deltaRadians.isFinite())
        lastMotionBlocked = false
        val delta = deltaRadians % (2.0 * PI)
        if (abs(delta) <= 1e-12) return false
        if (locomotionLocked) {
            frame = fixedObservationFrame(frame.angleRadians + delta)
            checkCompletion()
            return true
        }
        val steps = max(1, ceil(abs(delta) / (PI / 180.0)).toInt())
        val feet = feet(trackedHead)
        var changed = false
        repeat(steps) {
            val candidate = frame.rotated(delta / steps, trackedHead)
            val candidateSections = sectionsFor(candidate)
            val occupied = candidateSections.solids.any { occupied(it, feet, trackedHead) }
            if (candidate.world(feet).z < -1e-9 || candidate.world(trackedHead).z < playerHeadRadius ||
                occupied) {
                lastMotionBlocked = true
                checkCompletion()
                return changed
            }
            frame = candidate
            sectionCache = candidateSections
            changed = true
        }
        checkCompletion()
        return changed
    }

    fun resetAngle() {
        val delta = if (frame.angleRadians > PI) 2.0 * PI - frame.angleRadians else -frame.angleRadians
        rotate(delta)
    }

    /** Compatibility path for ground-only callers; native x/z are slice side/depth. */
    fun movePlanar(deltaLocal: Vec3): MotionResult {
        require(deltaLocal.finite())
        return move(Vec3(deltaLocal.x, 0.0, deltaLocal.z))
    }

    /** Artificial movement within the current slice. Native y is the fixed world Z axis.
     * Translate the section origin rather than the raw XR pose so both eyes and hands retain
     * their physical relationship, and sweep the entire capsule on combined XYZ movement. */
    fun move(deltaLocal: Vec3): MotionResult {
        require(deltaLocal.finite())
        lastMotionBlocked = false
        if (locomotionLocked) return MotionResult(false, false, completed)
        if (completed) return MotionResult(false, false, completed)
        val distance = deltaLocal.length()
        if (distance <= 1e-12) return MotionResult(false, false, completed)
        val steps = max(1, ceil(distance / 0.04).toInt())
        val requestedStep = deltaLocal * (1.0 / steps)
        var changed = false
        for (index in 0 until steps) {
            val start = feet(trackedHead)
            // VrSceneBuilder draws the shared reference ground at world Z=0. Descending
            // stops there even in lessons without a separate solid floor box.
            val minimumY = max(-playerFootWorld().z, playerHeadRadius + .001 - playerWorld().z)
            val step = requestedStep.copy(y = max(requestedStep.y, minimumY.coerceAtMost(0.0)))
            if (step.y > requestedStep.y + 1e-12) lastMotionBlocked = true
            if (step.lengthSquared() <= 1e-24) break
            val walls = sectionsFor(frame).solids
            if (sweepBlocked(walls, start, start + step) ||
                headSweepBlocked(walls, trackedHead, trackedHead + step)) {
                lastMotionBlocked = !pushAtContact(start, start + step)
                break
            }
            frame = SliceFrame(frame.angleRadians,
                frame.origin + frame.right * step.x + frame.up * step.y + frame.forward * step.z)
            changed = true
            checkCompletion()
            if (completed) break
        }
        return MotionResult(changed, lastMotionBlocked, completed)
    }

    /** Keep the actual XR pose, but offset the slice origin by any rejected walking distance.
     * Native rendering still uses the real stereo eye poses: translating the scene cancels
     * blocked head translation without changing head rotation, eye separation, or hand poses.
     * Every raw delta is consumed, so retreating from contact works immediately. */
    fun updateTrackedHead(localHead: Vec3, allowedHorizontalMotion: Vec3? = null): MotionResult {
        require(localHead.finite())
        if (locomotionLocked) {
            val firstSample = !hasTrackingSample
            val changed = firstSample || localHead != trackedHead
            if (firstSample) observationEyeHeight = localHead.y
            // Keep live tracking for the real eye/hand poses, while translating the entire
            // rendered slice to cancel all raw XYZ motion around the fixed observation point.
            trackedHead = localHead
            hasTrackingSample = true
            if (changed) frame = fixedObservationFrame(frame.angleRadians)
            physicalContact = false
            lastMotionBlocked = false
            checkCompletion()
            return MotionResult(changed, false, completed)
        }
        if (!hasTrackingSample) {
            val spawnFeet = playerFootWorld()
            trackedHead = localHead
            physicalVerticalCorrection = 0.0
            frame = SliceFrame(frame.angleRadians, spawnFeet - frame.right * localHead.x - frame.forward * localHead.z)
            hasTrackingSample = true
            physicalContact = !fitInitialEyeHeight()
            lastMotionBlocked = physicalContact
            checkCompletion()
            return MotionResult(true, physicalContact, completed)
        }
        val changed = (localHead - trackedHead).lengthSquared() > 1e-16
        val start = feet(trackedHead)
        val delta = localHead - trackedHead
        val horizontal = allowedHorizontalMotion ?: Vec3(delta.x, 0.0, delta.z)
        val walls = sectionsFor(frame).solids
        // Keep the existing horizontal response: contact with a wall must still allow a
        // clear crouch/stand movement instead of scaling away all raw vertical motion.
        val bodyFraction = safePhysicalFraction(horizontal) { fraction ->
            sweepBlocked(walls, start, start + horizontal * fraction)
        }
        val headDelta = horizontal * bodyFraction + Vec3(0.0, delta.y, 0.0)
        val startHeight = bodyHeight(trackedHead)
        val headFraction = safePhysicalFraction(headDelta) { fraction ->
            val nextHead = trackedHead + headDelta * fraction
            frame.world(nextHead).z <= playerHeadRadius ||
                headSweepBlocked(walls, trackedHead, nextHead) || walls.any {
                SliceGeometry.intersectsSweptCapsule(it, start, start + horizontal * (bodyFraction * fraction),
                    playerRadius, startHeight, bodyHeight(nextHead))
            }
        }
        val accepted = headDelta * headFraction
        // Use the accepted prefix, not the requested endpoint on the far side of a wall.
        if (stoneRun != null && bodyFraction < 1.0 && headFraction >= 1.0) {
            val here = start + horizontal * bodyFraction
            val contact = start + horizontal * min(1.0, bodyFraction + .003 / max(.003, horizontal.length()))
            pushAtContact(here, contact)
        }
        physicalContact = bodyFraction < 1.0 || headFraction < 1.0
        val rejected = delta - accepted
        if (rejected.lengthSquared() > 1e-24) {
            frame = SliceFrame(frame.angleRadians, frame.origin - frame.right * rejected.x -
                frame.up * rejected.y - frame.forward * rejected.z)
            physicalVerticalCorrection -= rejected.y
        }
        trackedHead = localHead
        lastMotionBlocked = physicalContact
        checkCompletion()
        return MotionResult(changed, physicalContact, completed)
    }

    /** A lesson may have moved the user freely. Adopt its final raw pose directly instead
     * of treating that displacement as gameplay movement through the previous goal. */
    fun restartLevel(localHead: Vec3? = null) {
        if (localHead != null) {
            require(localHead.finite())
            trackedHead = localHead
            hasTrackingSample = true
        }
        foldRun = level.fold?.let(::FoldExploration)
        stoneRun = level.stone?.let(::StoneRun)
        observationEyeHeight = trackedHead.y
        physicalVerticalCorrection = 0.0
        val startBasis = SliceFrame(level.startAngleRadians)
        frame = if (locomotionLocked) fixedObservationFrame(startBasis.angleRadians) else
            SliceFrame(startBasis.angleRadians, level.start - startBasis.right * trackedHead.x - startBasis.forward * trackedHead.z)
        completed = false
        physicalContact = false
        lastMotionBlocked = false
        observationStep = 0
        observationHoldSeconds = 0.0
        checkpointIds.clear()
        checkpointPose = null
        hintTier = 0
        missionRevision++
        foldWorld = null
        if (!locomotionLocked) {
            physicalContact = !fitInitialEyeHeight()
            lastMotionBlocked = physicalContact
        }
        checkCompletion()
    }

    /** Resume at the last physically reached landmark, rebased to the current raw XR pose. */
    fun retryAtCheckpoint(localHead: Vec3? = null): Boolean {
        val checkpoint = checkpointPose
        if (completed || level.expedition == null || checkpoint == null) {
            restartLevel(localHead)
            return false
        }
        if (localHead != null) {
            require(localHead.finite())
            trackedHead = localHead
            hasTrackingSample = true
        }
        val basis = SliceFrame(checkpoint.angle)
        physicalVerticalCorrection = 0.0
        frame = SliceFrame(basis.angleRadians, checkpoint.feet -
            basis.right * trackedHead.x - basis.forward * trackedHead.z)
        physicalContact = !fitInitialEyeHeight()
        lastMotionBlocked = physicalContact
        hintTier = 0
        missionRevision++
        checkCompletion()
        return true
    }

    /** A contacted lamp can only close a doorway outside the player's collision radius.
     * The selected world is shared by mesh generation, continuous movement and room tracking. */
    fun flipFold(): Boolean {
        val run = foldRun ?: return false
        if (completed || !run.flip()) return false
        foldWorld = FoldWorld.build(run.puzzle, run.bits)
        sectionCache = null
        hintTier = 0
        missionRevision++
        checkCompletion()
        return true
    }

    /** Hints are revealed deliberately, one tier at a time for the current objective. */
    fun requestHint(): Boolean {
        if (stoneRun != null && !completed) {
            hintTier = (hintTier + 1) % 4
            missionRevision++
            return true
        }
        val hints = currentMissionStage()?.hints ?: return false
        if (completed || hintTier >= hints.size) return false
        hintTier++
        missionRevision++
        return true
    }

    fun nextLevel(): Boolean {
        if (!completed) return false
        return nextLevelIndex?.let { selectLevel(it) } ?: false
    }

    /** All entry points share the same unlock guard. */
    fun selectLevel(index: Int): Boolean {
        if (index !in levels.indices || !progress.isUnlocked(index)) return false
        levelIndex = index
        restartLevel()
        return true
    }

    private fun checkCompletion() {
        if (completed) return
        checkMissionCheckpoints()
        foldRun?.observe(playerFootWorld(), frame)
        val objectiveComplete = when {
            level.geometryTopic != null -> observationsComplete
            else -> goalReady && SliceGeometry.sliceSphere(level.goal, frame) != null &&
                (playerFootWorld() - level.goal.center).length() <= level.goal.radius + 1e-9
        }
        if (objectiveComplete) {
            completed = true
            foldRun?.let { run ->
                run.completed = true
                hintTier = 0
            }
            if (progress.recordCompletion(levelIndex)) onProgressChanged(progress)
        }
    }

    private fun currentMissionStage(): MissionStage? = level.expedition?.stages?.get(checkpointIds.size)

    private fun checkMissionCheckpoints() {
        val mission = level.expedition ?: return
        val pending = mission.checkpoints.filter { it.id !in checkpointIds }
        val eligible = if (mission.ordered) pending.take(1) else pending
        val feet = playerFootWorld()
        for (checkpoint in eligible) {
            if (SliceGeometry.sliceSphere(checkpoint.volume, frame) == null ||
                (feet - checkpoint.volume.center).length() > checkpoint.volume.radius + 1e-9) continue
            checkpointIds += checkpoint.id
            // Save the reached point rather than the landmark center: it is the point whose
            // movement/collision checks succeeded and does not pull the player through a wall.
            checkpointPose = CheckpointPose(checkpoint.title, feet, frame.angleRadians)
            hintTier = 0
            missionRevision++
        }
    }

    private fun fixedObservationFrame(angle: Double): SliceFrame {
        val basis = SliceFrame(angle)
        val fixedHead = level.start + Vec4.Z * observationEyeHeight
        return SliceFrame(basis.angleRadians, fixedHead - basis.right * trackedHead.x -
            basis.up * trackedHead.y - basis.forward * trackedHead.z)
    }

    private fun safePhysicalFraction(delta: Vec3, blockedAt: (Double) -> Boolean): Double {
        if (!blockedAt(1.0)) return 1.0
        val distance = delta.length()
        if (distance <= 1e-12) return 0.0
        // Sweeping each prefix also catches a single tracking sample that crosses a thin
        // wall completely. A small clearance avoids trapping subsequent retreat at contact.
        var safe = 0.0
        var blocked = 1.0
        repeat(28) {
            val middle = (safe + blocked) * 0.5
            if (blockedAt(middle)) blocked = middle
            else safe = middle
        }
        return (safe - 0.001 / distance).coerceAtLeast(0.0)
    }

    /** Keep the collision and render mesh for an unchanged frame and its exact box inputs. */
    private class SectionCache(val frame: SliceFrame, boxes: List<Box4>, aligned: Boolean) {
        private val boxes = boxes.toList()
        private val solidByIndex by lazy(LazyThreadSafetyMode.NONE) {
            this.boxes.map { box ->
                when {
                    !box.solid -> null
                    aligned -> FoldSection.slice(box, frame)
                    else -> SliceGeometry.sliceCollisionBox(box, frame)
                }
            }
        }
        val solids by lazy(LazyThreadSafetyMode.NONE) { solidByIndex.filterNotNull() }
        val all by lazy(LazyThreadSafetyMode.NONE) {
            this.boxes.mapIndexedNotNull { index, box ->
                if (box.solid) solidByIndex[index] else SliceGeometry.sliceBox(box, frame)
            }
        }

        fun matches(candidate: SliceFrame, inputs: List<Box4>): Boolean =
            frame === candidate && boxes.size == inputs.size && boxes.indices.all { boxes[it] === inputs[it] }
    }

    private fun sectionsFor(candidate: SliceFrame): SectionCache {
        val boxes = world.boxes
        sectionCache?.let { if (it.matches(candidate, boxes)) return it }
        return SectionCache(candidate, boxes, aligned = level.fold != null || level.stone != null).also {
            if (candidate === frame) sectionCache = it
        }
    }

    private fun sweepBlocked(sections: List<BoxSection>, start: Vec3, end: Vec3): Boolean {
        val run = stoneRun
        if (run != null && run.blocks(frame.world(start), frame.world(end), playerRadius)) return true
        return sections.any {
            SliceGeometry.intersectsSweptCapsule(it, start, end, playerRadius, bodyHeight(trackedHead))
        }
    }
    private fun headSweepBlocked(sections: List<BoxSection>, start: Vec3, end: Vec3) = sections.any {
        SliceGeometry.intersectsSweptCapsule(it, sphereFeet(start), sphereFeet(end), playerHeadRadius, 2.0 * playerHeadRadius)
    }
    private fun occupied(section: BoxSection, feet: Vec3, head: Vec3): Boolean =
        SliceGeometry.intersectsCapsule(section, feet, playerRadius, bodyHeight(head)) ||
            SliceGeometry.intersectsCapsule(section, sphereFeet(head), playerHeadRadius, 2.0 * playerHeadRadius)
    private fun sphereFeet(head: Vec3) = head - Vec3(0.0, playerHeadRadius, 0.0)
    private fun bodyHeight(head: Vec3) = max(playerHeight, head.y + physicalVerticalCorrection + playerHeadRadius)
    private fun feet(head: Vec3) = Vec3(head.x, -physicalVerticalCorrection, head.z)

    /** A simulator pose can start above a roof or below the visible Z=0 ground. Fit only its
     * effective eye height to safety; neither the actual pose nor the spawn feet move. */
    private fun fitInitialEyeHeight(): Boolean {
        val sections = sectionsFor(frame).solids
        val base = feet(trackedHead)
        val feetZ = frame.world(base).z
        if (feetZ < -1e-9) return false
        val currentHeight = trackedHead.y + physicalVerticalCorrection
        val groundHeight = playerHeadRadius + .001 - feetZ
        val minimum = max(groundHeight, min(currentHeight, playerHeight - playerHeadRadius))
        fun clear(height: Double): Boolean {
            val head = trackedHead + Vec3(0.0, height - currentHeight, 0.0)
            return feetZ + height >= playerHeadRadius && sections.none { occupied(it, base, head) }
        }
        if (clear(currentHeight)) return true
        if (!clear(minimum)) return false
        if (minimum > currentHeight) {
            val correction = minimum - currentHeight
            physicalVerticalCorrection += correction
            frame = SliceFrame(frame.angleRadians, frame.origin + frame.up * correction)
            return true
        }
        if (minimum == currentHeight) return false
        var safe = minimum
        var blocked = currentHeight
        repeat(28) {
            val middle = (safe + blocked) * .5
            if (clear(middle)) safe = middle else blocked = middle
        }
        val correction = (safe - .001).coerceAtLeast(minimum) - currentHeight
        physicalVerticalCorrection += correction
        frame = SliceFrame(frame.angleRadians, frame.origin + frame.up * correction)
        return true
    }
    private fun Vec3.finite() = x.isFinite() && y.isFinite() && z.isFinite()
}
