// JVM_TARGET: 11

package foo.bar

import androidx.compose.runtime.snapshots.Snapshot
import com.tunjid.snapshottable.SnapshotSpec
import com.tunjid.snapshottable.Snapshottable

fun box(): String {
    val state = Counter.Immutable().toSnapshotMutable()
    // Flush anything recorded in the global snapshot while setting up.
    Snapshot.sendApplyNotifications()

    val applied = mutableListOf<Set<Any>>()
    val handle = Snapshot.registerApplyObserver { changed, _ ->
        applied += changed
    }

    try {
        // A snapshot taken before the update sees neither write.
        val before = Snapshot.takeSnapshot()
        state.update(name = "updated", count = 1)
        val sawOld = before.enter { state.name == "initial" && state.count == 0 }
        before.dispose()
        if (!sawOld) return "Fail 1"

        // Both writes are applied together, in one notification.
        if (applied.size != 1) return "Fail 2: ${applied.size} notifications"
        if (applied.single().size != 2) return "Fail 3: ${applied.single().size} objects"
        if (state.name != "updated" || state.count != 1) return "Fail 4"

        // Writes inside update can't be applied from a read-only snapshot.
        val readOnly = Snapshot.takeSnapshot()
        val threw = try {
            readOnly.enter { state.update(count = 2) }
            false
        } catch (e: IllegalStateException) {
            true
        } finally {
            readOnly.dispose()
        }
        if (!threw) return "Fail 5"
        if (state.count != 1) return "Fail 6"
    } finally {
        handle.dispose()
    }

    return "OK"
}

@Snapshottable
interface Counter {
    @SnapshotSpec
    data class Immutable(
        val name: String = "initial",
        val count: Int = 0,
    ) : Counter
}
