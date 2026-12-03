from pathlib import Path
p=Path(__file__).resolve().parent.parent/'workspace/coursier/modules/paths/src/main/java/coursier/paths/CachePath.java'
s=p.read_text()
old='''        try {
            synchronized (state.monitor) {
                // The owner monitor'''
new='''        try {
            // Nested calls already own the canonical monitor and OS handle. In particular,
            // do not wait for an alias monitor held by a caller queued behind this callback.
            if (Thread.holdsLock(state.ownerMonitor)) {
                synchronized (state.monitor) {
                    return callWithStructureLock(state, callable);
                }
            }

            // Keep the original folder-path key: older relocated versions use this exact
            // monitor too. Canonical state below still coordinates aliases in current copies.
            synchronized (("coursier-jvm-lock-" + cache.toString()).intern()) {
            synchronized (state.monitor) {
                // The owner monitor'''
assert old in s
s=s.replace(old,new,1)
old='''                }
            }
        } finally {
            // Queued and nested'''
new='''                }
            }
            }
        } finally {
            // Queued and nested'''
assert old in s
s=s.replace(old,new,1)
# Indent the canonical monitor block within the legacy compatibility monitor.
a=s.index('            synchronized (state.monitor) {',s.index('// Keep the original folder-path key'))
b=s.index('\n            }\n        } finally {',a)
s=s[:a]+'\n'.join('    '+line for line in s[a:b].split('\n'))+s[b:]
p.write_text('\n'.join(line.rstrip() for line in s.splitlines())+'\n')
