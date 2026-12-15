
package hu.flowforge.backend.repository;

import hu.flowforge.backend.domain.Workflow;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WorkflowRepository extends JpaRepository<Workflow, Long> {

}
