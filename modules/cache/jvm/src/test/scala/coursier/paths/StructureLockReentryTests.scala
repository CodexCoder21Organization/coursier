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
  }
}
