package norm.gradle

import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.Property
import javax.inject.Inject

internal open class NormExtensionImplementation @Inject constructor(objects: ObjectFactory) : NormExtension {
  override val databases: NamedDomainObjectContainer<Database> = objects.domainObjectContainer(Database::class.java)

  override val generateOnIdeSync: Property<Boolean> = objects.property(Boolean::class.java)
}
