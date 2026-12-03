package coursier.paths

import utest._

object StructureLockReentryTests extends TestSuite {
  val tests = Tests {
    test("File nested request keeps outer ownership") {
      StructureLockReentryProbe.main(Array("file", "same"))
    }
    test("Path nested request keeps outer ownership") {
      StructureLockReentryProbe.main(Array("path", "same"))
    }
    test("File dot alias keeps outer ownership") {
      StructureLockReentryProbe.main(Array("file", "dot"))
    }
    test("Path dot alias keeps outer ownership") {
      StructureLockReentryProbe.main(Array("path", "dot"))
    }
    test("File symbolic folder alias keeps outer ownership") {
      StructureLockReentryProbe.main(Array("file", "symlink"))
    }
    test("Path symbolic folder alias keeps outer ownership") {
      StructureLockReentryProbe.main(Array("path", "symlink"))
    }
    test("File relative folder alias keeps outer ownership") {
      StructureLockReentryProbe.main(Array("file", "relative"))
    }
    test("Path relative folder alias keeps outer ownership") {
      StructureLockReentryProbe.main(Array("path", "relative"))
    }
    test("File nested callback failure keeps outer ownership") {
      StructureLockReentryProbe.main(Array("file", "throw"))
    }
    test("Path nested callback failure keeps outer ownership") {
      StructureLockReentryProbe.main(Array("path", "throw"))
    }
    test("File to Path nested request keeps outer ownership") {
      StructureLockReentryProbe.main(Array("file", "mixed"))
    }
    test("Path to File nested request keeps outer ownership") {
      StructureLockReentryProbe.main(Array("path", "mixed"))
    }
  }
}
