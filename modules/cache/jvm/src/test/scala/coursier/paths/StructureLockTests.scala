package coursier.paths

import utest._

object StructureLockTests extends TestSuite {
  val tests = Tests {
    test("File callers keep one owner across queued and late arrivals") {
      StructureLockProbe.main(Array("file"))
    }
    test("Path callers keep one owner across queued and late arrivals") {
      StructureLockProbe.main(Array("path"))
    }
  }
}
