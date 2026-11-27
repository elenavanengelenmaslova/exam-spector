package nl.vintik.examspector.eval.store

/**
 * ServiceLoader hook so a gated remote eval can obtain the real [StoreSnapshotPort] without a compile-time
 * AWS dependency in this module. The real adapter lives under software/infra/aws (eval-aws), is on the test
 * runtime classpath only, and is created only after the caller is past its env gate.
 *
 * [create] never throws and never calls AWS: a misconfigured environment yields a port whose snapshots are
 * all null (unknowable), which [StoreStateCheck] never treats as "unchanged".
 */
interface StoreSnapshotPortFactory {
    fun create(): StoreSnapshotPort
}
