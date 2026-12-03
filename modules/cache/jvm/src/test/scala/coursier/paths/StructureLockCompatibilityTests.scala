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
  }
}
