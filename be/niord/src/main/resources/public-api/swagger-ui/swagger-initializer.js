// Starts Swagger UI on the public API's OpenAPI document. Served at /rest/public/v1/swagger-ui/swagger-initializer.js
// (ApiDocumentationRestService) in place of the file of the same name in the Swagger UI distribution.
//
// The document's address is relative to the page (/rest/public/v1/swagger-ui), so it is fetched from the host the
// page came from, and the document's server URL has no host either: "Try it out" calls the same host. No validator
// is called, so the page talks to no other host at all.
window.onload = function () {
  window.ui = SwaggerUIBundle({
    url: "openapi.json",
    dom_id: "#swagger-ui",
    deepLinking: true,
    validatorUrl: null,
    presets: [SwaggerUIBundle.presets.apis],
    layout: "BaseLayout"
  });
};
