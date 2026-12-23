
package hu.flowforge.backend.domain;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "workflows")
public class Workflow {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String name;

    private String description;

    @Column(nullable = false)
    private LocalDateTime createdAt;

    @Lob
    private String nodesJson;

    @Lob
    private String connectionsJson;

    public Workflow() {
        this.createdAt = LocalDateTime.now();
        this.nodesJson = "[]";
        this.connectionsJson = "[]";
    }

    public Workflow(String name, String description) {
        this.name = name;
        this.description = description;
        this.createdAt = LocalDateTime.now();
        this.nodesJson = "[]";
        this.connectionsJson = "[]";
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public String getNodesJson() {
        return nodesJson;
    }

    public void setNodesJson(String nodesJson) {
        this.nodesJson = nodesJson;
    }

    public String getConnectionsJson() {
        return connectionsJson;
    }

    public void setConnectionsJson(String connectionsJson) {
        this.connectionsJson = connectionsJson;
    }
}
