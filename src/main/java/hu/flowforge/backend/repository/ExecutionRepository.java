
package hu.flowforge.backend.repository;

import hu.flowforge.backend.domain.Execution;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ExecutionRepository
        extends JpaRepository<Execution, Long> {

    List<Execution> findByWorkflowIdOrderByStartedAtDesc(Long workflowId);
}
