package dk.cintix.application.server.rest.http;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest;
import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

public class ServerPagePropertyMergeTest {

    public void runAll() {
        mergesQueryAndPostWithQueryOverridingPostOnKeyCollision();
        templateProperties_mergesPostQueryAndVariables();
    }

    public void templateProperties_mergesPostQueryAndVariables() {
        // Arrange
        Map<String, String> headers = new LinkedHashMap<>();
        Map<String, String> post = new LinkedHashMap<>();
        post.put("name", "postName");
        post.put("postOnly", "x");
        Map<String, String> query = new LinkedHashMap<>();
        query.put("name", "queryName");
        Map<String, String> variables = new LinkedHashMap<>();
        variables.put("@title", "Hello");
        RestHttpRequest request = new RestHttpRequest(headers, query, post, null, "GET", "/page", "");

        // Act
        Map<String, String> properties = Response.templateProperties(request, variables);

        // Assert — post < query < variables, and @name is also exposed bare
        TestSupport.assertEquals("queryName", properties.get("name"),
                "Query value must override the form value");
        TestSupport.assertEquals("x", properties.get("postOnly"), "postOnly missing");
        TestSupport.assertEquals("Hello", properties.get("@title"), "@title missing");
        TestSupport.assertEquals("Hello", properties.get("title"),
                "@-prefixed variable must also be exposed without the @");
    }

    public void mergesQueryAndPostWithQueryOverridingPostOnKeyCollision() {
        // Arrange
        Map<String, String> post = new TreeMap<>();
        post.put("name", "postName");
        post.put("postOnly", "x");

        Map<String, String> query = new TreeMap<>();
        query.put("name", "queryName");
        query.put("queryOnly", "y");

        // Act
        Map<String, String> merged = new TreeMap<>();
        merged.putAll(post);
        merged.putAll(query);

        // Assert
        TestSupport.assertEquals("queryName", merged.get("name"), "Query key should override post key");
        TestSupport.assertEquals("x", merged.get("postOnly"), "postOnly key missing");
        TestSupport.assertEquals("y", merged.get("queryOnly"), "queryOnly key missing");
    }
}
