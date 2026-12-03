Mechanism: current path resolution checks file existence, then resolves the same file after an older relocated owner has deleted it. NoSuchFileException escapes before folder waiting begins. Reproducer: delegating filesystem pauses after a successful file existence check, releases the real older owner's public callback, waits for its public call to finish (including deletion), then returns the true existence result. Current public File request must still complete once with its callback result.

| Resource | Creator/owner | End/re-entry | Public observation/test |
|---|---|---|---|
| Older ownership/channel | Unchanged relocated CachePath public File call | Public call completes after callback release | Current request survives file disappearance between existence and real-path calls |
| Canonical pathname | Current public call, real filesystem provider | Missing file is ordinary handover, directory remains | Same callback completes once; subsequent real File and Path calls succeed |
| Current ownership/state | Existing outer current call | Nested callbacks reuse ownership; final caller releases state | Existing 25 package tests retained; exact package ten runs |
| Provider scheduling gate | Test-owned wrapper of real filesystem | One successful file existence read; release old owner and join | Ordering recorded, no manufactured exception, no repeated-volume verdict |
