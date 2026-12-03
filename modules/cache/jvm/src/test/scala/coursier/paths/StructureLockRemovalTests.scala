package coursier.paths

import utest._

object StructureLockRemovalTests extends TestSuite {
  val tests = Tests {
    test("Current File caller survives an older owner removing its file after an existence check") {
      StructureLockRemovalProbe.main(Array.empty[String])
    }
  }
}
