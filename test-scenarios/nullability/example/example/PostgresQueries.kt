package example

import java.sql.ResultSet
import java.sql.SQLException
import java.util.UUID
import kotlin.Any
import kotlin.Boolean
import kotlin.IllegalStateException
import kotlin.Long
import kotlin.String
import kotlin.Unit
import kotlin.jvm.Throws
import norm.Many
import norm.NormDriver
import norm.Query
import norm.RollbackException
import norm.TransactionScope
import norm.TransactionalConnectionProvider

public class PostgresQueries(
  private val connectionProvider: TransactionalConnectionProvider,
) : Queries {
  private val driver: NormDriver = NormDriver(connectionProvider)

  @Throws(
    SQLException::class,
    IllegalStateException::class,
  )
  override fun transaction(readOnly: Boolean, body: TransactionScope.() -> Unit) {
    connectionProvider.transaction(readOnly, body)
  }

  @Throws(
    SQLException::class,
    IllegalStateException::class,
    RollbackException::class,
  )
  override fun <R> transactionWithResult(readOnly: Boolean, body: TransactionScope.() -> R): R = connectionProvider.transactionWithResult(readOnly, body)

  override fun <T : Any> findClaimingRuns(
    deploymentId: UUID,
    runLimit: Long,
    mapper: (claimed_by_workflow_id: String, claimed_by_run_id: String) -> T,
  ): Many<T> {
    val sql = """
        |SELECT DISTINCT claimed_by_workflow_id, claimed_by_run_id
        |FROM prefix_enumeration_backlog
        |WHERE deployment_id = ?
        |  AND claimed
        |  AND completed_at IS NULL
        |  AND claimed_by_workflow_id IS NOT NULL
        |  AND claimed_by_run_id IS NOT NULL
        |LIMIT ?
        """.trimMargin()
    val rowReader: ResultSet.() -> T = {
      mapper(
        getString(1),
        getString(2),
      )
    }
    return driver.queryMany(sql, rowReader) {
      setObject(1, deploymentId)
      setLong(2, runLimit)
    }
  }

  private fun <T : Any> departmentHeadcountByRollup(resultSet: ResultSet, mapper: (name: String?, headcount: Long) -> T): T = resultSet.run {
    mapper(
      getString(1),
      getLong(2),
    )
  }

  override fun <T : Any> departmentHeadcountByRollup(mapper: (name: String?, headcount: Long) -> T): Many<T> {
    val sql = """
        |SELECT name, COUNT(*) AS headcount
        |FROM department
        |GROUP BY ROLLUP (name)
        """.trimMargin()
    val rowReader: ResultSet.() -> T = {
      departmentHeadcountByRollup(this, mapper)
    }
    return driver.queryMany(sql, rowReader)
  }

  override fun <T : Any> departmentHeadcountByRollupDynamically(mapper: (name: String?, headcount: Long) -> T): Query<T> {
    val sql = """
        |SELECT name, COUNT(*) AS headcount
        |FROM department
        |GROUP BY ROLLUP (name)
        """.trimMargin()
    val rowReader: ResultSet.() -> T = {
      departmentHeadcountByRollup(this, mapper)
    }
    return driver.dynamic(sql, rowReader)
  }

  private fun <T> departmentNameLowerByRollup(resultSet: ResultSet, mapper: (name_lower: String?) -> T): T = resultSet.run {
    mapper(
      getString(1),
    )
  }

  override fun <T> departmentNameLowerByRollup(mapper: (name_lower: String?) -> T): Many<T> {
    val sql = """
        |SELECT lower(name) AS name_lower
        |FROM department
        |GROUP BY ROLLUP (lower(name))
        """.trimMargin()
    val rowReader: ResultSet.() -> T = {
      departmentNameLowerByRollup(this, mapper)
    }
    return driver.queryMany(sql, rowReader)
  }

  override fun <T> departmentNameLowerByRollupDynamically(mapper: (name_lower: String?) -> T): Query<T> {
    val sql = """
        |SELECT lower(name) AS name_lower
        |FROM department
        |GROUP BY ROLLUP (lower(name))
        """.trimMargin()
    val rowReader: ResultSet.() -> T = {
      departmentNameLowerByRollup(this, mapper)
    }
    return driver.dynamic(sql, rowReader)
  }

  private fun <T : Any> employeesByDepartment(resultSet: ResultSet, mapper: (id: Long, full_name: String?) -> T): T = resultSet.run {
    mapper(
      getLong(1),
      getString(2),
    )
  }

  override fun <T : Any> employeesByDepartment(mapper: (id: Long, full_name: String?) -> T): Many<T> {
    val sql = """
        |SELECT department.id, employee.full_name
        |FROM department
        |LEFT JOIN employee ON employee.department_id = department.id
        """.trimMargin()
    val rowReader: ResultSet.() -> T = {
      employeesByDepartment(this, mapper)
    }
    return driver.queryMany(sql, rowReader)
  }

  override fun <T : Any> employeesByDepartmentDynamically(mapper: (id: Long, full_name: String?) -> T): Query<T> {
    val sql = """
        |SELECT department.id, employee.full_name
        |FROM department
        |LEFT JOIN employee ON employee.department_id = department.id
        """.trimMargin()
    val rowReader: ResultSet.() -> T = {
      employeesByDepartment(this, mapper)
    }
    return driver.dynamic(sql, rowReader)
  }

  private fun <T> employeesByDepartmentFiltered(resultSet: ResultSet, mapper: (full_name: String?) -> T): T = resultSet.run {
    mapper(
      getString(1),
    )
  }

  override fun <T> employeesByDepartmentFiltered(mapper: (full_name: String?) -> T): Many<T> {
    val sql = """
        |SELECT employee.full_name
        |FROM department
        |LEFT JOIN employee ON employee.department_id = department.id
        |WHERE employee.full_name IS NOT NULL
        """.trimMargin()
    val rowReader: ResultSet.() -> T = {
      employeesByDepartmentFiltered(this, mapper)
    }
    return driver.queryMany(sql, rowReader)
  }

  override fun <T> employeesByDepartmentFilteredDynamically(mapper: (full_name: String?) -> T): Query<T> {
    val sql = """
        |SELECT employee.full_name
        |FROM department
        |LEFT JOIN employee ON employee.department_id = department.id
        |WHERE employee.full_name IS NOT NULL
        """.trimMargin()
    val rowReader: ResultSet.() -> T = {
      employeesByDepartmentFiltered(this, mapper)
    }
    return driver.dynamic(sql, rowReader)
  }

  override fun <T : Any> widgetByLowerCode(code: String, mapper: (code: String) -> T): Many<T> {
    val sql = """
        |SELECT code
        |FROM widget
        |WHERE lower(code) = ?
        """.trimMargin()
    val rowReader: ResultSet.() -> T = {
      mapper(
        getString(1),
      )
    }
    return driver.queryMany(sql, rowReader) {
      setString(1, code)
    }
  }

  private fun <T> clearAccountNote(resultSet: ResultSet, mapper: (note: String?) -> T): T = resultSet.run {
    mapper(
      getString(1),
    )
  }

  override fun <T> clearAccountNote(mapper: (note: String?) -> T): Many<T> {
    val sql = """
        |UPDATE account
        |SET note = NULL
        |WHERE note IS NOT NULL
        |RETURNING note
        """.trimMargin()
    val rowReader: ResultSet.() -> T = {
      clearAccountNote(this, mapper)
    }
    return driver.queryMany(sql, rowReader)
  }

  override fun <T> clearAccountNoteDynamically(mapper: (note: String?) -> T): Query<T> {
    val sql = """
        |UPDATE account
        |SET note = NULL
        |WHERE note IS NOT NULL
        |RETURNING note
        """.trimMargin()
    val rowReader: ResultSet.() -> T = {
      clearAccountNote(this, mapper)
    }
    return driver.dynamic(sql, rowReader)
  }

  private fun <T : Any> departmentNameMatchesAnyEmployeeViaDerivedTable(resultSet: ResultSet, mapper: (name_matches: Boolean) -> T): T = resultSet.run {
    mapper(
      getBoolean(1),
    )
  }

  override fun <T : Any> departmentNameMatchesAnyEmployeeViaDerivedTable(mapper: (name_matches: Boolean) -> T): Many<T> {
    val sql = """
        |SELECT department.name = ANY (SELECT names.full_name FROM (SELECT full_name FROM employee) names) AS name_matches
        |FROM department
        """.trimMargin()
    val rowReader: ResultSet.() -> T = {
      departmentNameMatchesAnyEmployeeViaDerivedTable(this, mapper)
    }
    return driver.queryMany(sql, rowReader)
  }

  override fun <T : Any> departmentNameMatchesAnyEmployeeViaDerivedTableDynamically(mapper: (name_matches: Boolean) -> T): Query<T> {
    val sql = """
        |SELECT department.name = ANY (SELECT names.full_name FROM (SELECT full_name FROM employee) names) AS name_matches
        |FROM department
        """.trimMargin()
    val rowReader: ResultSet.() -> T = {
      departmentNameMatchesAnyEmployeeViaDerivedTable(this, mapper)
    }
    return driver.dynamic(sql, rowReader)
  }

  private fun <T : Any> departmentNameMatchesAnyEmployeeViaCte(resultSet: ResultSet, mapper: (name_matches: Boolean) -> T): T = resultSet.run {
    mapper(
      getBoolean(1),
    )
  }

  override fun <T : Any> departmentNameMatchesAnyEmployeeViaCte(mapper: (name_matches: Boolean) -> T): Many<T> {
    val sql = """
        |WITH employee_names AS (SELECT full_name FROM employee)
        |SELECT department.name = ANY (SELECT full_name FROM employee_names) AS name_matches
        |FROM department
        """.trimMargin()
    val rowReader: ResultSet.() -> T = {
      departmentNameMatchesAnyEmployeeViaCte(this, mapper)
    }
    return driver.queryMany(sql, rowReader)
  }

  override fun <T : Any> departmentNameMatchesAnyEmployeeViaCteDynamically(mapper: (name_matches: Boolean) -> T): Query<T> {
    val sql = """
        |WITH employee_names AS (SELECT full_name FROM employee)
        |SELECT department.name = ANY (SELECT full_name FROM employee_names) AS name_matches
        |FROM department
        """.trimMargin()
    val rowReader: ResultSet.() -> T = {
      departmentNameMatchesAnyEmployeeViaCte(this, mapper)
    }
    return driver.dynamic(sql, rowReader)
  }
}
