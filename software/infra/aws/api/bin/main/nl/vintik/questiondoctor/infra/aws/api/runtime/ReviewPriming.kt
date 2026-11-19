package nl.vintik.questiondoctor.infra.aws.api.runtime

import org.crac.Context
import org.crac.Resource

/**
 * SnapStart priming hook.
 *
 * Registered with the CRaC global context so that, when the published-version snapshot is created
 * (`SnapStart.ApplyOn: PublishedVersions`), [beforeCheckpoint] forces lazily-initialised singletons —
 * the Koin graph, the Bedrock client, and the `kotlinx.serialization` serializers — to initialise and
 * warms serializer reflection. This way a restored execution environment starts with the scaffolding
 * already built instead of paying that cost on the first request.
 *
 * The [warmUp] lambda does only framework/client initialisation. It captures **no per-request state** —
 * no credentials, clocks, random seeds, or caller data — in the snapshot, so restore is safe and the
 * stateless-privacy invariant (R11.1) holds: no payload content is ever part of initialisation.
 *
 * [afterRestore] is intentionally a no-op: there is nothing to reconstruct after restore because the
 * snapshot already captured the fully-initialised scaffolding.
 */
internal class ReviewPriming(
    private val warmUp: () -> Unit,
) : Resource {
    override fun beforeCheckpoint(context: Context<out Resource>) {
        warmUp()
    }

    override fun afterRestore(context: Context<out Resource>) {
        // No-op: the snapshot already holds the initialised scaffolding; nothing to restore.
    }
}
