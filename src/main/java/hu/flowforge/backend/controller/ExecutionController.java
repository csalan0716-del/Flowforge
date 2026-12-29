package hu.flowforge.backend.controller;

import hu.flowforge.backend.domain.Execution;
import hu.flowforge.backend.service.ExecutionService;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/executions")
@CrossOrigin(origins = {
        "http://localhost:4200",
        "http://127.0.0.1:4200",
        "http://localhost:5567",
        "http://127.0.0.1:5567"
})
public class ExecutionController {

    private final ExecutionService executionService;

    public ExecutionController(ExecutionService executionService) {
        this.executionService = executionService;
    }

    @PostMapping("/{workflowId}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Execution executeWorkflow(@PathVariable Long workflowId) {
        return executionService.startWorkflow(workflowId);
    }

    @GetMapping("/{executionId}")
    public Execution getExecution(@PathVariable Long executionId) {
        return executionService.getExecution(executionId);
    }
}