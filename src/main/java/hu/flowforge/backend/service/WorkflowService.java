
package hu.flowforge.backend.service;

import hu.flowforge.backend.domain.Workflow;
import hu.flowforge.backend.repository.WorkflowRepository;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

@Service
public class WorkflowService {

    private final WorkflowRepository workflowRepository;

    public WorkflowService(WorkflowRepository workflowRepository) {
        this.workflowRepository = workflowRepository;
    }

    public Workflow createWorkflow(Workflow workflow) {
        return workflowRepository.save(workflow);
    }

    public List<Workflow> getAllWorkflows() {
        return workflowRepository.findAll();
    }

    public Optional<Workflow> getWorkflowById(Long id) {
        return workflowRepository.findById(id);
    }


    public Workflow updateWorkflow(Long id, Workflow updatedWorkflow) {
        Workflow existingWorkflow = workflowRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Workflow not found: " + id));

        existingWorkflow.setName(updatedWorkflow.getName());
        existingWorkflow.setDescription(updatedWorkflow.getDescription());
        existingWorkflow.setNodesJson(updatedWorkflow.getNodesJson());
        existingWorkflow.setConnectionsJson(updatedWorkflow.getConnectionsJson());

        return workflowRepository.save(existingWorkflow);
    }


    public void deleteWorkflow(Long id) {
        workflowRepository.deleteById(id);
    }
}
