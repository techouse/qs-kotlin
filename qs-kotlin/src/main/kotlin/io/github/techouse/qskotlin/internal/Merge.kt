package io.github.techouse.qskotlin.internal

import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Undefined
import java.util.IdentityHashMap
import java.util.SortedMap

internal object Merge {
    /**
     * Merges two objects, where the source object overrides or extends the target object.
     * - If the source is a Map, it will merge its entries into the target.
     * - If the source is an Iterable, it will append or merge its items by index.
     * - If the source is a primitive, it will combine with the target following qs semantics
     *   (including overflow and strictMerge conflict tracking).
     *
     * @param target The target object to merge into.
     * @param source The source object to merge from.
     * @param options Optional decode options for merging behavior.
     * @param copyState Optional structured-input copy memo for copy-on-unpack and copy-on-write.
     * @param activePairs Optional active-pair identity guard for structured-input merges (null on
     *   query-string decodes; post-`v6.17.1` safety exception derived from `6b64e77`, Decision D6).
     * @return The merged object.
     */
    fun merge(
        target: Any?,
        source: Any?,
        options: DecodeOptions = DecodeOptions(),
        copyState: CopyState? = null,
        activePairs: MutableSet<MergePairKey>? = null,
        owned: MutableSet<Any>? = null,
    ): Any? {
        var result: Any? = null
        val ctx = MergeContext(copyState, activePairs, owned)
        val stack = ctx.stack
        val budget = ctx.budget

        stack.add(
            MergeFrame(
                target = target,
                source = source,
                options = options,
                onResult = { value -> result = value },
            ),
        )

        while (stack.isNotEmpty()) {
            val frame = stack.last()

            when (frame.phase) {
                MergePhase.START -> startFrame(ctx, frame)

                MergePhase.MAP_ITER -> {
                    @Suppress("UNCHECKED_CAST")
                    var mergeTarget =
                        resolveReplacement(frame.mergeTarget!!, copyState) as MutableMap<Any?, Any?>
                    frame.mergeTarget = mergeTarget
                    val liveSourceMap =
                        frame.sourceMap?.let { resolveReplacement(it, copyState) as Map<*, *> }
                    if (liveSourceMap != null && liveSourceMap !== frame.lastCheckedSourceMap) {
                        frame.lastCheckedSourceMap = liveSourceMap
                        val livePure = ctx.sourceNeedsPureIdentity(liveSourceMap)
                        frame.sourceRequiresPureIdentity = livePure
                        frame.sourceRequiresHybridIdentity =
                            !livePure && ctx.sourceNeedsHybridIdentity(liveSourceMap)
                    }
                    if (
                        !frame.sourceRequiresPureIdentity &&
                            ctx.identityMapsWithStringKeys.isNotEmpty() &&
                            liveSourceMap is IdentityHashMap<*, *> &&
                            liveSourceMap in ctx.identityMapsWithStringKeys
                    ) {
                        frame.sourceRequiresPureIdentity = true
                        frame.sourceRequiresHybridIdentity = false
                    }
                    val needsPureIdentity =
                        frame.sourceRequiresPureIdentity && mergeTarget !is IdentityHashMap<*, *>
                    val needsHybridIdentity =
                        !needsPureIdentity &&
                            frame.sourceRequiresHybridIdentity &&
                            mergeTarget !is IdentityHashMap<*, *> &&
                            mergeTarget !is HybridIdentityMap
                    if (needsPureIdentity || needsHybridIdentity) {
                        budget?.spend(mergeTarget)
                        val widened: MutableMap<Any?, Any?> =
                            if (needsPureIdentity) IdentityHashMap() else HybridIdentityMap()
                        for ([k, v] in mergeTarget) {
                            widened[k] = v
                        }
                        copyMapMetadata(mergeTarget, widened)
                        ctx.made(widened)
                        recordWidened(mergeTarget, widened, copyState)
                        ctx.onTargetWidened(mergeTarget, widened)
                        mergeTarget = widened
                        frame.mergeTarget = widened
                    }
                    val sourceIsOverflow = liveSourceMap != null && isOverflow(liveSourceMap)
                    val targetIsOverflow = isOverflow(mergeTarget)
                    val targetIsConflict = !targetIsOverflow && isConflict(mergeTarget)
                    val sourceKeys = frame.sourceKeys!!
                    if (frame.sourceKeyIndex < sourceKeys.size) {
                        val keyPos = frame.sourceKeyIndex++
                        val key = sourceKeys[keyPos]
                        val rawEntryValue =
                            if (liveSourceMap != null) {
                                liveSourceMap[key]
                            } else {
                                frame.sourceList!![frame.sourceListIndices!![keyPos]]
                            }
                        val entryValue = resolveReplacement(rawEntryValue, copyState)

                        val sourceKeyIsGenerated =
                            sourceIsOverflow && isLiveGeneratedKey(liveSourceMap, key)

                        var effectiveKey: Any? = key
                        val uniquePre = frame.preExistingUniqueStringKeys
                        if (
                            uniquePre != null &&
                                liveSourceMap !is IdentityHashMap<*, *> &&
                                key is String &&
                                !mergeTarget.containsKey(key) &&
                                (frame.sourceMap == null ||
                                    targetIsOverflow ||
                                    sourceIsOverflow ||
                                    targetIsConflict) &&
                                (parseCanonicalIndex(key) != null ||
                                    sourceKeyIsGenerated ||
                                    isKeyInGeneratedIndices(mergeTarget, key))
                        ) {
                            val existingRef = uniquePre[key]
                            if (existingRef != null) {
                                effectiveKey = existingRef
                            }
                        }

                        var contains = false
                        var matchedSortedKey: Any? = null
                        var widenNeeded = false
                        if (mergeTarget is SortedMap<*, *>) {
                            try {
                                contains = mergeTarget.containsKey(effectiveKey)
                            } catch (_: ClassCastException) {
                                widenNeeded = true
                            } catch (_: NullPointerException) {
                                widenNeeded = true
                            }
                            if (!widenNeeded && contains) {
                                matchedSortedKey =
                                    try {
                                        findSortedMapMatchedKey(mergeTarget, effectiveKey)
                                    } catch (_: ClassCastException) {
                                        widenNeeded = true
                                        null
                                    } catch (_: NullPointerException) {
                                        widenNeeded = true
                                        null
                                    }
                                if (
                                    !widenNeeded &&
                                        (targetIsOverflow || sourceIsOverflow) &&
                                        matchedSortedKey != effectiveKey
                                ) {
                                    val targetIsGenerated =
                                        matchedSortedKey is String &&
                                            isKeyInGeneratedIndices(mergeTarget, matchedSortedKey)
                                    if (
                                        sourceKeyIsGenerated ||
                                            targetIsGenerated ||
                                            parseCanonicalIndex(effectiveKey) != null ||
                                            parseCanonicalIndex(matchedSortedKey) != null
                                    ) {
                                        widenNeeded = true
                                    }
                                }
                            }
                        } else {
                            contains = mergeTarget.containsKey(effectiveKey)
                        }

                        if (!widenNeeded && !contains && mergeTarget is SortedMap<*, *>) {
                            try {
                                mergeTarget[effectiveKey] = entryValue
                                ctx.recordWrittenKey(mergeTarget, effectiveKey)
                            } catch (_: ClassCastException) {
                                widenNeeded = true
                            } catch (_: NullPointerException) {
                                widenNeeded = true
                            }
                        } else if (!widenNeeded && !contains) {
                            mergeTarget[effectiveKey] = entryValue
                            ctx.recordWrittenKey(mergeTarget, effectiveKey)
                        }

                        if (widenNeeded) {
                            budget?.spend(mergeTarget)
                            frame.sourceKeyIndex--
                            val remainingKeys =
                                sourceKeys.subList(frame.sourceKeyIndex, sourceKeys.size)
                            val widened: MutableMap<Any?, Any?> =
                                when {
                                    hasEqualDistinctStringKeys(mergeTarget.keys) ||
                                        hasEqualDistinctStringKeys(remainingKeys) ->
                                        IdentityHashMap()
                                    hasEqualDistinctKeys(mergeTarget.keys) ||
                                        hasEqualDistinctKeys(remainingKeys) ||
                                        hasEqualDistinctNonStringKeys(
                                            mergeTarget.keys,
                                            remainingKeys,
                                        ) -> HybridIdentityMap()
                                    targetIsOverflow || sourceIsOverflow -> OverflowMap()
                                    targetIsConflict -> ConflictMap()
                                    else -> LinkedHashMap(mergeTarget.size + remainingKeys.size)
                                }
                            for ([k, v] in mergeTarget) {
                                widened[k] = v
                            }
                            if (targetIsOverflow || (targetIsConflict && !sourceIsOverflow)) {
                                copyMapMetadata(mergeTarget, widened)
                            }
                            ctx.made(widened)
                            recordWidened(mergeTarget, widened, copyState)
                            ctx.onTargetWidened(mergeTarget, widened)
                            frame.mergeTarget = widened
                            if (frame.preExistingUniqueStringKeys == null) {
                                frame.preExistingUniqueStringKeys =
                                    ctx.buildUniquePreExistingStringKeys(
                                        widened,
                                        liveSourceMap,
                                        remainingKeys,
                                    )
                            }
                            continue
                        }

                        if (contains) {
                            val targetKey =
                                if (mergeTarget is SortedMap<*, *>) matchedSortedKey
                                else effectiveKey
                            val childTarget = mergeTarget[targetKey]
                            frame.hasPendingWriteKey = true
                            frame.pendingWriteKey = targetKey
                            stack.add(
                                MergeFrame(
                                    target = childTarget,
                                    source = entryValue,
                                    options = frame.options,
                                    onResult = { value ->
                                        val writeKey = frame.pendingWriteKey
                                        frame.hasPendingWriteKey = false
                                        frame.pendingWriteKey = null
                                        @Suppress("UNCHECKED_CAST")
                                        val activeTarget =
                                            resolveReplacement(frame.mergeTarget!!, copyState)
                                                as MutableMap<Any?, Any?>
                                        frame.mergeTarget = activeTarget
                                        activeTarget[writeKey] = value
                                        ctx.recordWrittenKey(activeTarget, writeKey)
                                        val activeSource =
                                            frame.sourceMap?.let {
                                                resolveReplacement(it, copyState) as Map<*, *>
                                            }
                                        ctx.applyPostKeyMetadata(
                                            activeTarget,
                                            activeSource,
                                            key,
                                            writeKey,
                                        )
                                    },
                                ),
                            )
                            continue
                        }

                        ctx.applyPostKeyMetadata(mergeTarget, liveSourceMap, key, effectiveKey)
                        continue
                    }

                    if (liveSourceMap != null && isOverflow(liveSourceMap)) {
                        inheritOverflowIndex(mergeTarget, getOverflowMaxIndex(liveSourceMap)!!)
                    }
                    // An overflow map that absorbed an object is an object past the limit now.
                    if (sourceKeys.isNotEmpty() && isOverflow(mergeTarget)) {
                        markNamedOverflow(mergeTarget)
                    }

                    ctx.finishFrame(frame, mergeTarget)
                    continue
                }

                MergePhase.OVERFLOW_ITER -> {
                    val overflowTarget = frame.overflowTarget!!
                    val entries = frame.overflowEntries!!
                    if (frame.overflowIndex >= entries.size) {
                        ctx.finishFrame(frame, overflowTarget)
                        continue
                    }

                    val [key, item] = entries[frame.overflowIndex++]
                    if (overflowTarget.containsKey(key)) {
                        val targetItem = resolveReplacement(overflowTarget[key], copyState)
                        if (isObjectLike(targetItem) && isObjectLike(item)) {
                            stack.add(
                                MergeFrame(
                                    target = targetItem,
                                    source = item,
                                    options = frame.options,
                                    onResult = { value -> overflowTarget[key] = value },
                                ),
                            )
                        } else {
                            // Any other value at a taken index goes after the highest one.
                            val [next, nextStr] =
                                nextFreeIndex(
                                    overflowTarget,
                                    getOverflowMaxIndex(overflowTarget)!!,
                                    null,
                                )
                            overflowTarget[nextStr] = item
                            overflowTarget.maxIndex = next
                            if (next > MAX_SAFE_ARRAY_INDEX) {
                                recordGeneratedOverflowKey(overflowTarget, next, nextStr)
                            }
                        }
                    } else {
                        overflowTarget[key] = item
                        val sourceMap = frame.source as? Map<*, *>
                        val index =
                            if (sourceMap == null) parseCanonicalIndex(key)
                            else overflowIndex(sourceMap, key)
                        if (index == null) {
                            overflowTarget.named = true
                        } else {
                            if (index > overflowTarget.maxIndex) overflowTarget.maxIndex = index
                            if (index > MAX_SAFE_ARRAY_INDEX)
                                recordGeneratedOverflowKey(overflowTarget, index, key)
                        }
                    }
                    continue
                }

                MergePhase.LIST_ITER -> {
                    val sourceList = frame.sourceList!!
                    var targetList = frame.targetList!!

                    if (frame.listIndex >= frame.sourceListLength) {
                        // The scan for the limit, or the copy into a set or map. A sparse
                        // list knows how many values it holds, so it is only read to copy it.
                        if (
                            !frame.countedTarget &&
                                (frame.targetIsSet ||
                                    frame.sawUndefined ||
                                    (targetList.size > frame.options.listLimit &&
                                        (targetList !is SparseList ||
                                            targetList.occupied > frame.options.listLimit)))
                        ) {
                            budget?.spend(targetList)
                        }
                        if (!frame.options.parseLists && frame.sawUndefined) {
                            val normalized = ctx.made(LinkedHashMap<String, Any?>())
                            targetList.forEachDefined { i, v -> normalized[i.toString()] = v }
                            ctx.finishFrame(frame, normalized)
                            continue
                        }

                        val merged: Any =
                            if (frame.targetIsSet) {
                                copyState?.mergeSet(targetList) ?: targetList.toSet()
                            } else if (
                                targetList.size > frame.options.listLimit &&
                                    countDefined(targetList) > frame.options.listLimit
                            ) {
                                if (frame.options.throwOnLimitExceeded) {
                                    throw listLimitExceeded(frame.options.listLimit)
                                }
                                ctx.made(listToOverflowMap(targetList))
                            } else {
                                targetList
                            }
                        ctx.finishFrame(frame, merged)
                        continue
                    }

                    val pos = frame.listIndex++
                    val idx = frame.sourceListIndices?.get(pos) ?: pos
                    val item = resolveReplacement(sourceList[idx], copyState)
                    if (item is Undefined) {
                        continue
                    }

                    if (idx < targetList.size && targetList[idx] !is Undefined) {
                        val childTarget = targetList[idx]
                        if (isObjectLike(childTarget) && isObjectLike(item)) {
                            stack.add(
                                MergeFrame(
                                    target = childTarget,
                                    source = item,
                                    options = frame.options,
                                    onResult = { value -> frame.targetList!![idx] = value },
                                ),
                            )
                            continue
                        }

                        if (targetList.size == Int.MAX_VALUE) {
                            if (frame.options.throwOnLimitExceeded) {
                                throw listLimitExceeded(frame.options.listLimit)
                            }
                            val overflow = ctx.made(listToOverflowMap(targetList))
                            val nextIndex = targetList.size.toLong()
                            overflow[nextIndex.toString()] = item
                            overflow.maxIndex = nextIndex
                            val remaining = ArrayList<Pair<String, Any?>>()
                            while (frame.listIndex < frame.sourceListLength) {
                                val nextPos = frame.listIndex++
                                val nextIdx = frame.sourceListIndices?.get(nextPos) ?: nextPos
                                val nextItem = resolveReplacement(sourceList[nextIdx], copyState)
                                if (nextItem !is Undefined) {
                                    remaining.add(nextIdx.toString() to nextItem)
                                }
                            }
                            if (remaining.isEmpty()) {
                                ctx.finishFrame(frame, overflow)
                            } else {
                                frame.overflowTarget = overflow
                                frame.overflowEntries = remaining
                                frame.overflowIndex = 0
                                frame.phase = MergePhase.OVERFLOW_ITER
                            }
                            continue
                        }
                        targetList.add(item)
                        continue
                    }

                    if (targetList is SparseList) {
                        targetList.write(idx, item)
                        continue
                    }
                    // Sets have encounter order but no empty positions.
                    if (frame.targetIsSet && idx >= targetList.size) {
                        targetList.add(item)
                        continue
                    }
                    // Keep wide gaps (or strided writes past MAX_DENSE_GAP) sparse so structured
                    // input lists stay linear in occupied entries while retaining identity via
                    // origin.
                    if (
                        !frame.targetIsSet &&
                            ctx.isOwned(targetList) &&
                            (idx - targetList.size > MAX_DENSE_GAP ||
                                (idx > targetList.size && targetList.size >= MAX_DENSE_GAP))
                    ) {
                        val oldList = targetList
                        if (!frame.countedTarget) {
                            budget?.spend(oldList)
                            frame.countedTarget = true
                        }
                        val isInputCopy = copyState != null && oldList in copyState.copiedContainers
                        val sparse =
                            SparseList(
                                    origin = if (isInputCopy) oldList else null,
                                    isConflict = oldList is ConflictList,
                                )
                                .apply {
                                    oldList.forEachDefined(::write)
                                    if (oldList.size > size) extendLength(oldList.size)
                                }
                        owned?.add(sparse)
                        if (isInputCopy) {
                            copyState.copiedContainers.add(sparse)
                            copyState.widenedReplacements[oldList] = sparse
                            ctx.onListPromoted(oldList, sparse)
                        }
                        frame.targetList = sparse
                        sparse.write(idx, item)
                        continue
                    }
                    if (idx > targetList.size) copyState?.paddedLists?.add(targetList)
                    while (targetList.size <= idx) {
                        targetList.add(Undefined.Companion())
                    }
                    targetList[idx] = item
                    continue
                }
            }
        }

        return result
    }

    private fun startFrame(ctx: MergeContext, frame: MergeFrame) {
        val copyState = ctx.copyState
        val activePairs = ctx.activePairs
        val owned = ctx.owned
        val budget = ctx.budget
        val options = frame.options

        val currentTarget = resolveReplacement(frame.target, copyState)
        val currentSource = resolveReplacement(frame.source, copyState)

        // Only a hole (`undefined`) is the absence of a value. `null`, `""`, `0`, and
        // `false` are values to merge (Node qs 6.17.2).
        if (currentSource is Undefined) {
            ctx.finishFrame(frame, currentTarget)
            return
        }

        if (
            activePairs != null &&
                frame.activePairKey == null &&
                isContainerForCycleGuard(currentTarget) &&
                isContainerForCycleGuard(currentSource)
        ) {
            val pairKey = MergePairKey(currentTarget!!, currentSource!!)
            if (!activePairs.add(pairKey)) {
                ctx.finishFrame(frame, currentTarget)
                return
            }
            frame.activePairKey = pairKey
            ctx.indexActiveFrame(currentTarget, frame)
            if (currentTarget !== currentSource) {
                ctx.indexActiveFrame(currentSource, frame)
            }
        }

        val listLikeTarget =
            ctx.made(listLikeOverflowTarget(currentTarget, currentSource, copyState))
        if (listLikeTarget != null) {
            budget?.spend(currentSource)
            if (listLikeTarget !== currentTarget) budget?.spend(currentTarget)
            frame.overflowTarget = listLikeTarget
            frame.overflowEntries = listLikeEntries(currentSource, copyState)
            frame.overflowIndex = 0
            frame.phase = MergePhase.OVERFLOW_ITER
            return
        }

        val targetIterable = iterableFacet(currentTarget, copyState)
        if (currentSource !is Map<*, *>) {
            when {
                currentTarget is List<*> -> {
                    @Suppress("UNCHECKED_CAST")
                    fun writableList(): MutableList<Any?> {
                        val list =
                            when {
                                currentTarget is MutableList<*> && ctx.isOwned(currentTarget) ->
                                    currentTarget as MutableList<Any?>
                                currentTarget is ConflictList ->
                                    ConflictList().apply { addAll(currentTarget) }
                                // Copy what it holds, not the gap before a far index.
                                currentTarget is SparseList -> currentTarget.cloneDetached()
                                currentTarget is SingleSlotList ||
                                    currentSource is SingleSlotList ||
                                    currentSource is SparseList ->
                                    SparseList().apply {
                                        currentTarget.forEachDefined(::write)
                                        if (currentTarget.size > size) {
                                            extendLength(currentTarget.size)
                                        }
                                    }
                                else -> ArrayList(currentTarget)
                            }
                        owned?.add(list)
                        return list
                    }
                    if (currentSource is Iterable<*>) {
                        val sized =
                            currentSource is Collection<*> && ctx.hasKnownSize(currentSource)
                        if (sized) budget?.spend(currentSource)
                        val targetList = writableList()
                        frame.countedTarget = targetList !== currentTarget
                        if (frame.countedTarget) budget?.spend(currentTarget)
                        val rawSourceList: List<Any?> =
                            currentSource as? List<*>
                                ?: currentSource
                                    .map { ctx.unpackIfNeeded(it, true, currentSource) }
                                    .also { budget?.markRead(currentSource) }
                        if (!sized) ctx.spendRead(currentSource, rawSourceList)
                        // Snapshot a self-merge so in-place writes to targetList do
                        // not disturb source reads.
                        val sourceList: List<Any?> =
                            if (rawSourceList === targetList) {
                                if (rawSourceList is SparseList) {
                                    rawSourceList.cloneDetached()
                                } else {
                                    ArrayList(rawSourceList)
                                }
                            } else {
                                rawSourceList
                            }
                        frame.targetList = targetList
                        frame.sourceList = sourceList
                        if (sourceList is SparseList) {
                            val indices = sourceList.definedIndices()
                            frame.sourceListIndices = indices
                            frame.sourceListLength = indices.size
                            frame.listIndex = 0
                        } else {
                            frame.sourceListIndices = null
                            frame.sourceListLength = sourceList.size
                            frame.listIndex = (sourceList as? SingleSlotList)?.slot ?: 0
                        }
                        frame.targetIsSet = false
                        if (!options.parseLists && !frame.countedTarget) {
                            budget?.spend(targetList)
                            frame.countedTarget = true
                        }
                        // Only read when lists are disabled, so skip the scan
                        // otherwise.
                        frame.sawUndefined =
                            !options.parseLists &&
                                (hasUndefinedHoles(targetList) || hasUndefinedHoles(sourceList))
                        frame.phase = MergePhase.LIST_ITER
                        return
                    }

                    // List + Scalar (U21: count occupied elements, not Undefined holes)
                    // The whole list is read to copy it, or to scan it for holes at
                    // the limit. A sparse list knows how many values it holds.
                    val readsTarget =
                        !(currentTarget is MutableList<*> && ctx.isOwned(currentTarget)) ||
                            (currentTarget.size >= options.listLimit &&
                                currentTarget !is SparseList)
                    budget?.spend(if (readsTarget) currentTarget else currentSource)
                    val merged: Any =
                        if (
                            (currentTarget.size >= options.listLimit &&
                                countDefined(currentTarget) >= options.listLimit) ||
                                currentTarget.size == Int.MAX_VALUE
                        ) {
                            if (options.throwOnLimitExceeded) {
                                throw listLimitExceeded(options.listLimit)
                            }
                            // The copy into a map, unless it was counted above.
                            if (!readsTarget) budget?.spend(currentTarget)
                            val nextIndex = currentTarget.size.toLong()
                            val overflow = ctx.made(listToOverflowMap(currentTarget))
                            overflow[nextIndex.toString()] = currentSource
                            overflow.maxIndex = nextIndex
                            overflow
                        } else {
                            writableList().apply { add(currentSource) }
                        }
                    ctx.finishFrame(frame, merged)
                    return
                }

                targetIterable != null -> {
                    // Only a set is always read whole. Another collection is joined to the
                    // source as one entry, unless its members turn out to be positional.
                    val countsTargetRead =
                        currentTarget is Set<*> && !ctx.hasKnownSize(currentTarget)
                    if (currentTarget is Set<*> && !countsTargetRead) {
                        budget?.spend(currentTarget)
                    }
                    val targetValues =
                        if (currentTarget is Set<*>) setMergeCandidates(currentTarget)
                        else targetIterable
                    if (currentSource is Iterable<*>) {
                        val sourceValues =
                            if (currentTarget is Set<*> && currentSource is Set<*>)
                                setMergeCandidates(currentSource)
                            else currentSource
                        val sourceItems = sourceValues as? List<*> ?: sourceValues.toList()
                        ctx.spendRead(currentSource, sourceItems)
                        val targetItems =
                            if (currentTarget is Set<*>) targetValues.toList() else null
                        val positionalTarget =
                            if (positionalMembers(sourceItems) != null) {
                                positionalMembers(
                                    targetItems ?: targetValues,
                                    budget.takeIf { currentTarget !is Set<*> },
                                )
                            } else {
                                null
                            }
                        if (countsTargetRead) {
                            ctx.spendRead(currentTarget, checkNotNull(targetItems))
                        }
                        if (positionalTarget != null) {
                            val normalizeToMap =
                                !frame.options.parseLists &&
                                    (hasUndefinedHoles(positionalTarget) ||
                                        hasUndefinedHoles(sourceItems))
                            val targetEntries =
                                if (normalizeToMap && currentTarget is MergedSet) currentTarget
                                else positionalTarget
                            val sourceEntries =
                                if (normalizeToMap && currentSource is MergedSet) currentSource
                                else sourceItems
                            val targetList =
                                targetEntries
                                    .mapTo(ArrayList()) {
                                        ctx.unpackIfNeeded(it, true, targetIterable)
                                    }
                                    .also { budget?.markRead(targetIterable) }
                            val fromNonList = currentSource !is List<*>
                            val sourceList =
                                if (sourceEntries is SingleSlotList || sourceEntries is SparseList)
                                    sourceEntries
                                else
                                    sourceEntries
                                        .map {
                                            ctx.unpackIfNeeded(it, fromNonList, currentSource)
                                        }
                                        .also { if (fromNonList) budget?.markRead(currentSource) }
                            frame.targetList = targetList
                            frame.sourceList = sourceList
                            if (sourceList is SparseList) {
                                val indices = sourceList.definedIndices()
                                frame.sourceListIndices = indices
                                frame.sourceListLength = indices.size
                                frame.listIndex = 0
                            } else {
                                frame.sourceListIndices = null
                                frame.sourceListLength = sourceList.size
                                frame.listIndex = (sourceList as? SingleSlotList)?.slot ?: 0
                            }
                            frame.targetIsSet = currentTarget is Set<*>
                            frame.countedTarget = true
                            frame.sawUndefined =
                                !frame.options.parseLists &&
                                    (hasUndefinedHoles(targetList) || hasUndefinedHoles(sourceList))
                            frame.phase = MergePhase.LIST_ITER
                            return
                        }

                        val fromNonList = currentSource !is List<*>
                        val filteredSource =
                            when (sourceItems) {
                                is SingleSlotList ->
                                    if (sourceItems.element is Undefined) emptyList()
                                    else listOf(resolveReplacement(sourceItems.element, copyState))
                                is SparseList -> {
                                    val out = ArrayList<Any?>(sourceItems.occupied)
                                    sourceItems.forEachSlot { _, v ->
                                        out.add(resolveReplacement(v, copyState))
                                    }
                                    out
                                }
                                else ->
                                    sourceItems
                                        .filterNot { it is Undefined }
                                        .map {
                                            resolveReplacement(
                                                ctx.unpackIfNeeded(it, fromNonList, currentSource),
                                                copyState,
                                            )
                                        }
                                        .also { if (fromNonList) budget?.markRead(currentSource) }
                            }
                        val merged =
                            when (currentTarget) {
                                is Set<*> -> {
                                    val base =
                                        checkNotNull(targetItems)
                                            .filterNot { it is Undefined }
                                            .map { ctx.unpackIfNeeded(it, true, currentTarget) }
                                            .also { budget?.markRead(currentTarget) }
                                    val elements = base + filteredSource
                                    copyState?.mergeSet(elements) ?: elements.toSet()
                                }

                                else ->
                                    enforceListLimit(
                                        listOf(currentTarget) + filteredSource,
                                        options,
                                    )
                            }
                        ctx.finishFrame(frame, merged)
                        return
                    }

                    budget?.spend(currentSource)
                    val merged =
                        when (currentTarget) {
                            is Set<*> -> {
                                var read = 0
                                val base =
                                    targetValues
                                        .filterNot {
                                            read++
                                            it is Undefined
                                        }
                                        .map { ctx.unpackIfNeeded(it, true, currentTarget) }
                                        .also { budget?.markRead(currentTarget) }
                                if (countsTargetRead) ctx.spendReadEntries(currentTarget, read)
                                val elements = base + currentSource
                                copyState?.mergeSet(elements) ?: elements.toSet()
                            }

                            else -> ctx.made(limitedPair(currentTarget, currentSource, options))
                        }
                    ctx.finishFrame(frame, merged)
                    return
                }

                currentTarget is Map<*, *> -> {
                    ctx.startMapTargetNonMapSource(frame, currentTarget, currentSource)
                    return
                }

                else -> {
                    val countsSourceRead =
                        currentSource is Iterable<*> &&
                            !(currentSource is Collection<*> && ctx.hasKnownSize(currentSource))
                    if (!countsSourceRead) budget?.spend(currentSource)
                    // Stays 0 unless the branch below that drops holes runs.
                    var read = 0
                    val merged =
                        when (currentSource) {
                            is Iterable<*> -> {
                                val fromNonList = currentSource !is List<*>
                                val targetPrefix =
                                    if (currentTarget is Undefined) emptyList()
                                    else listOf(currentTarget)
                                val combined =
                                    when (currentSource) {
                                        is SingleSlotList -> {
                                            val prefixLen = targetPrefix.size.toLong()
                                            val shiftedIndex =
                                                prefixLen + currentSource.slot.toLong()
                                            if (shiftedIndex >= Int.MAX_VALUE.toLong()) {
                                                if (options.throwOnLimitExceeded) {
                                                    throw listLimitExceeded(options.listLimit)
                                                }
                                                ctx.made(OverflowMap()).apply {
                                                    if (currentTarget !is Undefined) {
                                                        this["0"] = currentTarget
                                                    }
                                                    if (currentSource.element !is Undefined) {
                                                        this[shiftedIndex.toString()] =
                                                            currentSource.element
                                                    }
                                                    maxIndex = shiftedIndex
                                                }
                                            } else {
                                                SparseList().apply {
                                                    addAll(targetPrefix)
                                                    write(
                                                        shiftedIndex.toInt(),
                                                        currentSource.element,
                                                    )
                                                    owned?.add(this)
                                                }
                                            }
                                        }

                                        is SparseList -> {
                                            val prefixLen = targetPrefix.size.toLong()
                                            val shiftedSize =
                                                prefixLen + currentSource.size.toLong()
                                            if (shiftedSize > Int.MAX_VALUE.toLong()) {
                                                if (options.throwOnLimitExceeded) {
                                                    throw listLimitExceeded(options.listLimit)
                                                }
                                                ctx.made(OverflowMap()).apply {
                                                    if (currentTarget !is Undefined) {
                                                        this["0"] = currentTarget
                                                    }
                                                    currentSource.forEachSlot { i, v ->
                                                        this[(prefixLen + i.toLong()).toString()] =
                                                            v
                                                    }
                                                    maxIndex = shiftedSize - 1L
                                                }
                                            } else {
                                                SparseList().apply {
                                                    addAll(targetPrefix)
                                                    currentSource.forEachSlot { i, v ->
                                                        write(prefixLen.toInt() + i, v)
                                                    }
                                                    if (shiftedSize.toInt() > size) {
                                                        extendLength(shiftedSize.toInt())
                                                    }
                                                    owned?.add(this)
                                                }
                                            }
                                        }

                                        else ->
                                            if (fromNonList) {
                                                targetPrefix +
                                                    currentSource
                                                        .filterNot {
                                                            read++
                                                            it is Undefined
                                                        }
                                                        .map {
                                                            ctx.unpackIfNeeded(
                                                                it,
                                                                true,
                                                                currentSource,
                                                            )
                                                        }
                                                        .also { budget?.markRead(currentSource) }
                                            } else {
                                                targetPrefix + currentSource
                                            }
                                    }
                                // A source that is no list is always filtered above.
                                if (countsSourceRead) {
                                    ctx.spendReadEntries(currentSource, read)
                                }
                                if (combined is List<*>) {
                                    ctx.made(enforceListLimit(combined, options))
                                } else {
                                    combined
                                }
                            }

                            else ->
                                if (currentTarget is Undefined) {
                                    ctx.made(enforceListLimit(listOf(currentSource), options))
                                } else {
                                    ctx.made(limitedPair(currentTarget, currentSource, options))
                                }
                        }
                    ctx.finishFrame(frame, merged)
                    return
                }
            }
        }

        ctx.startMapSource(frame, currentTarget, currentSource, targetIterable)
    }
}
