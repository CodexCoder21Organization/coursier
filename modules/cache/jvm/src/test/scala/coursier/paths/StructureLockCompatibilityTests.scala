package coursier.paths

import utest._

object StructureLockCompatibilityTests extends TestSuite {
  val tests = Tests {
    test("Older relocated caller waits for the current callback") {
      StructureLockCompatibilityProbe.main(Array("current-owner"))
    }
    test("Current caller waits for the older relocated callback") {
      StructureLockCompatibilityProbe.main(Array("legacy-owner"))
    }
    test("Older relocated dot-alias caller waits for the current callback") {
      StructureLockCompatibilityProbe.main(Array("current-owner", "dot"))
    }
    test("Current dot-alias caller waits for the older relocated callback") {
      StructureLockCompatibilityProbe.main(Array("legacy-owner", "dot"))
    }
    test("Older relocated relative caller waits for the current callback") {
      StructureLockCompatibilityProbe.main(Array("current-owner", "relative"))
    }
    test("Current relative caller waits for the older relocated callback") {
      StructureLockCompatibilityProbe.main(Array("legacy-owner", "relative"))
    }
  }
}
