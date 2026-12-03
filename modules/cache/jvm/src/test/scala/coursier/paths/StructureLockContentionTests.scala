package coursier.paths

import utest._

object StructureLockContentionTests extends TestSuite {
  val tests = Tests {
    test("Concurrent mixed callers preserve ownership across independent roots") {
      StructureLockContentionProbe.main(Array.empty[String])
    }
  }
}
