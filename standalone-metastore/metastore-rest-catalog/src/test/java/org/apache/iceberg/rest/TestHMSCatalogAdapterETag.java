/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package org.apache.iceberg.rest;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.apache.iceberg.BaseTable;
import org.apache.iceberg.PartitionSpec;
import org.apache.iceberg.Schema;
import org.apache.iceberg.Snapshot;
import org.apache.iceberg.SnapshotRef;
import org.apache.iceberg.SortOrder;
import org.apache.iceberg.TableMetadata;
import org.apache.iceberg.TableOperations;
import org.apache.iceberg.catalog.Catalog;
import org.apache.iceberg.catalog.Catalog.TableBuilder;
import org.apache.iceberg.catalog.SupportsNamespaces;
import org.apache.iceberg.catalog.TableIdentifier;
import org.apache.iceberg.catalog.ViewCatalog;
import org.apache.iceberg.exceptions.ForbiddenException;
import org.apache.iceberg.exceptions.NoSuchTableException;
import org.apache.iceberg.relocated.com.google.common.collect.ImmutableMap;
import org.apache.iceberg.rest.HTTPRequest.HTTPMethod;
import org.apache.iceberg.rest.credentials.Credential;
import org.apache.iceberg.rest.credentials.ImmutableCredential;
import org.apache.iceberg.rest.requests.CreateTableRequest;
import org.apache.iceberg.rest.requests.RegisterTableRequest;
import org.apache.iceberg.rest.requests.UpdateTableRequest;
import org.apache.iceberg.rest.responses.LoadTableResponse;
import org.apache.iceberg.types.Types;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class TestHMSCatalogAdapterETag {

  private static final String TABLE_PATH = "v1/namespaces/accounting/tables/my_table";
  private static final String TABLES_PATH = "v1/namespaces/accounting/tables";
  private static final String REGISTER_PATH = "v1/namespaces/accounting/register";
  private static final String STALE_METADATA_LOCATION =
      "file:///tmp/table/metadata/00001-a.metadata.json";
  private static final String METADATA_LOCATION =
      "file:///tmp/table/metadata/00002-b.metadata.json";
  private static final Map<String, String> DEFAULT_SNAPSHOT_PARAMS =
      ImmutableMap.of(
          RESTCatalogProperties.SNAPSHOTS_QUERY_PARAMETER,
          RESTCatalogProperties.SnapshotMode.ALL.name().toLowerCase(Locale.ROOT));

  private Catalog catalog;
  private IcebergAuthorizer authorizer;
  private BaseTable table;
  private TableOperations operations;
  private HMSCatalogAdapter adapter;
  private HttpServletResponse response;
  private StringWriter stringWriter;
  private TableMetadata initialMetadata;

  @BeforeEach
  void setup() throws Exception {
    catalog =
        Mockito.mock(
            Catalog.class,
            Mockito.withSettings().extraInterfaces(SupportsNamespaces.class, ViewCatalog.class));
    authorizer = Mockito.mock(IcebergAuthorizer.class);

    Schema schema = new Schema(Types.NestedField.required(1, "id", Types.IntegerType.get()));

    Snapshot snap1 = Mockito.mock(Snapshot.class);
    Mockito.when(snap1.snapshotId()).thenReturn(1L);
    Mockito.when(snap1.sequenceNumber()).thenReturn(1L);
    Mockito.when(snap1.timestampMillis()).thenReturn(1000L);

    Snapshot snap2 = Mockito.mock(Snapshot.class);
    Mockito.when(snap2.snapshotId()).thenReturn(2L);
    Mockito.when(snap2.sequenceNumber()).thenReturn(2L);
    Mockito.when(snap2.timestampMillis()).thenReturn(2000L);

    initialMetadata =
        TableMetadata.buildFromEmpty(2)
            .setLocation("file:///tmp/table")
            .addSchema(schema)
            .setDefaultPartitionSpec(PartitionSpec.unpartitioned())
            .setDefaultSortOrder(SortOrder.unsorted())
            .addSnapshot(snap1)
            .addSnapshot(snap2)
            .setBranchSnapshot(2L, SnapshotRef.MAIN_BRANCH)
            .discardChanges()
            .withMetadataLocation(METADATA_LOCATION)
            .build();

    table = Mockito.mock(BaseTable.class);
    operations = Mockito.mock(TableOperations.class);
    Mockito.when(table.operations()).thenReturn(operations);
    Mockito.when(operations.current()).thenReturn(initialMetadata);
    Mockito.when(catalog.loadTable(Mockito.any(TableIdentifier.class))).thenReturn(table);

    adapter = new HMSCatalogAdapter("test_catalog", catalog, authorizer, null, List.of());

    response = Mockito.mock(HttpServletResponse.class);
    stringWriter = new StringWriter();
    Mockito.when(response.getWriter()).thenReturn(new PrintWriter(stringWriter));
  }

  private <T extends RESTResponse> T execute(
      HTTPMethod method,
      String path,
      Map<String, String> queryParams,
      Object body,
      HttpServletResponse resp) throws Exception {
    return execute(method, path, Map.of(), queryParams, body, resp);
  }

  private <T extends RESTResponse> T execute(
      HTTPMethod method,
      String path,
      Map<String, String> headers,
      Map<String, String> queryParams,
      Object body,
      HttpServletResponse resp) throws Exception {
    return adapter.execute(method, path, Set.of(), headers, queryParams, body, resp);
  }

  @AfterEach
  void tearDown() {
    if (adapter != null) {
      adapter.close();
    }
  }

  @Test
  void testLoadTableReturnsETagHeader() throws Exception {
    LoadTableResponse res =
        execute(HTTPMethod.GET, TABLE_PATH, DEFAULT_SNAPSHOT_PARAMS, null, response);

    Assertions.assertNotNull(res, "Response should not be null");

    String expectedETag = ETagProvider.of(METADATA_LOCATION, DEFAULT_SNAPSHOT_PARAMS);
    Assertions.assertTrue(
        expectedETag.startsWith("\"") && expectedETag.endsWith("\""),
        "ETag must be quoted per RFC 9110");

    Mockito.verify(response).setHeader("ETag", expectedETag);
  }

  @Test
  void testLoadTableWithoutSnapshotsParamMatchesDefaultAllETag() throws Exception {
    String expectedETag = ETagProvider.of(METADATA_LOCATION, DEFAULT_SNAPSHOT_PARAMS);
    Map<String, String> headers = Map.of("If-None-Match", expectedETag);

    LoadTableResponse res =
        execute(HTTPMethod.GET, TABLE_PATH, headers, Map.of(), null, response);

    Assertions.assertNull(res, "Response must be null on 304 Not Modified");
    Mockito.verify(response).setStatus(HttpServletResponse.SC_NOT_MODIFIED);
    Mockito.verify(response).setHeader("ETag", expectedETag);
  }

  @Test
  void testLoadTableWithUnquotedIfNoneMatchFallsBackTo200() throws Exception {
    String currentETag = ETagProvider.of(METADATA_LOCATION, DEFAULT_SNAPSHOT_PARAMS);
    // Client omits RFC 9110 double quotes around an otherwise valid ETag
    String unquotedETag = currentETag.replace("\"", "");

    LoadTableResponse res =
        execute(
            HTTPMethod.GET,
            TABLE_PATH,
            Map.of("If-None-Match", unquotedETag),
            DEFAULT_SNAPSHOT_PARAMS,
            null,
            response);

    Assertions.assertNotNull(res, "Malformed If-None-Match must fall back to 200 OK");
    Mockito.verify(response, Mockito.never()).setStatus(HttpServletResponse.SC_NOT_MODIFIED);
    Mockito.verify(response, Mockito.never()).setStatus(HttpServletResponse.SC_BAD_REQUEST);
    Mockito.verify(response).setHeader("ETag", currentETag);
  }

  @Test
  void testLoadTableWithWildcardIfNoneMatchReturns400AndNoETag() throws Exception {
    LoadTableResponse res =
        execute(
            HTTPMethod.GET,
            TABLE_PATH,
            Map.of("If-None-Match", "*"),
            DEFAULT_SNAPSHOT_PARAMS,
            null,
            response);

    Assertions.assertNull(res, "Response must be null when If-None-Match is '*'");
    Mockito.verify(response).setStatus(HttpServletResponse.SC_BAD_REQUEST);
    Mockito.verify(response, Mockito.never()).setHeader(Mockito.eq("ETag"), Mockito.anyString());
    Assertions.assertTrue(stringWriter.toString().contains("BadRequestException"));
    Assertions.assertTrue(stringWriter.toString().contains(TableETags.WILDCARD_IF_NONE_MATCH_ERROR));
  }

  @Test
  void testDifferentSnapshotModeProducesDifferentETag() throws Exception {
    Map<String, String> queryParamsRefs =
        Map.of(
            RESTCatalogProperties.SNAPSHOTS_QUERY_PARAMETER,
            RESTCatalogProperties.SnapshotMode.REFS.name().toLowerCase(Locale.ROOT));

    String eTagAll = ETagProvider.of(METADATA_LOCATION, DEFAULT_SNAPSHOT_PARAMS);
    String eTagRefs = ETagProvider.of(METADATA_LOCATION, queryParamsRefs);

    Assertions.assertNotEquals(eTagAll, eTagRefs, "ETag must differ for different snapshot modes");

    Map<String, String> headers = Map.of("If-None-Match", eTagAll);
    LoadTableResponse res =
        execute(HTTPMethod.GET, TABLE_PATH, headers, queryParamsRefs, null, response);

    Assertions.assertNotNull(
        res, "Response should not be null when snapshot mode query param changes");
    Mockito.verify(response, Mockito.never()).setStatus(HttpServletResponse.SC_NOT_MODIFIED);
    Mockito.verify(response).setHeader("ETag", eTagRefs);
  }

  @Test
  void testLoadTableWithVendedCredentialsSkipsVendingOn304AndAttachesOn200() throws Exception {
    IcebergVendedCredentialProvider credentialProvider =
        Mockito.mock(IcebergVendedCredentialProvider.class);
    Credential vendedCred =
        ImmutableCredential.builder()
            .prefix("s3://bucket/table")
            .config(Map.of("s3.access-key-id", "test-key"))
            .build();
    Mockito.when(credentialProvider.vend(Mockito.anyString(), Mockito.any(), Mockito.any()))
        .thenReturn(List.of(vendedCred));

    String currentETag = ETagProvider.of(METADATA_LOCATION, DEFAULT_SNAPSHOT_PARAMS);
    String staleETag = ETagProvider.of(STALE_METADATA_LOCATION, DEFAULT_SNAPSHOT_PARAMS);
    try (HMSCatalogAdapter vendedAdapter =
        new HMSCatalogAdapter("test_catalog", catalog, authorizer, credentialProvider, List.of())) {
      // Matching ETag returns 304 without body and avoids credential vending
      LoadTableResponse cachedRes =
          vendedAdapter.execute(
              HTTPMethod.GET,
              TABLE_PATH,
              Set.of(AccessDelegationMode.VENDED_CREDENTIALS),
              Map.of("If-None-Match", currentETag),
              DEFAULT_SNAPSHOT_PARAMS,
              null,
              response);
      Assertions.assertNull(cachedRes);
      Mockito.verify(response).setStatus(HttpServletResponse.SC_NOT_MODIFIED);
      Mockito.verify(response).setHeader("ETag", currentETag);
      Mockito.verify(credentialProvider, Mockito.never())
          .vend(Mockito.anyString(), Mockito.any(), Mockito.any());

      // Stale ETag falls back to 200 and attaches vended credentials
      HttpServletResponse okResponse = mockResponse(new StringWriter());
      LoadTableResponse freshRes =
          vendedAdapter.execute(
              HTTPMethod.GET,
              TABLE_PATH,
              Set.of(AccessDelegationMode.VENDED_CREDENTIALS),
              Map.of("If-None-Match", staleETag),
              DEFAULT_SNAPSHOT_PARAMS,
              null,
              okResponse);
      Assertions.assertNotNull(freshRes);
      Assertions.assertEquals(List.of(vendedCred), freshRes.credentials());
      Mockito.verify(okResponse).setHeader("ETag", currentETag);
      Mockito.verify(credentialProvider).vend(Mockito.anyString(), Mockito.any(), Mockito.any());
    }
  }

  @Test
  void testLoadTableChecksPermissionBeforeETag() throws Exception {
    Mockito.when(catalog.loadTable(Mockito.any(TableIdentifier.class)))
        .thenThrow(new ForbiddenException("Access denied"));
    String matchingETag = ETagProvider.of(METADATA_LOCATION, DEFAULT_SNAPSHOT_PARAMS);

    LoadTableResponse matchingRes =
        execute(
            HTTPMethod.GET,
            TABLE_PATH,
            Map.of("If-None-Match", matchingETag),
            DEFAULT_SNAPSHOT_PARAMS,
            null,
            response);
    Assertions.assertNull(matchingRes);
    Mockito.verify(response).setStatus(HttpServletResponse.SC_FORBIDDEN);
    Mockito.verify(response, Mockito.never()).setStatus(HttpServletResponse.SC_NOT_MODIFIED);
    Mockito.verify(response, Mockito.never()).setHeader(Mockito.eq("ETag"), Mockito.anyString());

    HttpServletResponse wildcardResponse = mockResponse(new StringWriter());
    LoadTableResponse wildcardRes =
        execute(
            HTTPMethod.GET,
            TABLE_PATH,
            Map.of("If-None-Match", "*"),
            DEFAULT_SNAPSHOT_PARAMS,
            null,
            wildcardResponse);
    Assertions.assertNull(wildcardRes);
    Mockito.verify(wildcardResponse).setStatus(HttpServletResponse.SC_FORBIDDEN);
    Mockito.verify(wildcardResponse, Mockito.never()).setStatus(HttpServletResponse.SC_BAD_REQUEST);
    Mockito.verify(wildcardResponse, Mockito.never())
        .setHeader(Mockito.eq("ETag"), Mockito.anyString());
  }

  @Test
  void testLoadTableMissingTableWithMatchingIfNoneMatchReturns404AndNoETag() throws Exception {
    Mockito.when(catalog.loadTable(Mockito.any(TableIdentifier.class)))
        .thenThrow(new NoSuchTableException("Table does not exist"));
    String matchingETag = ETagProvider.of(METADATA_LOCATION, DEFAULT_SNAPSHOT_PARAMS);

    LoadTableResponse res =
        execute(
            HTTPMethod.GET,
            TABLE_PATH,
            Map.of("If-None-Match", matchingETag),
            DEFAULT_SNAPSHOT_PARAMS,
            null,
            response);

    Assertions.assertNull(res);
    Mockito.verify(response).setStatus(HttpServletResponse.SC_NOT_FOUND);
    Mockito.verify(response, Mockito.never()).setStatus(HttpServletResponse.SC_NOT_MODIFIED);
    Mockito.verify(response, Mockito.never()).setHeader(Mockito.eq("ETag"), Mockito.anyString());
  }

  @Test
  void testCreateTableSetsETagHeader() throws Exception {
    TableBuilder builder = Mockito.mock(TableBuilder.class, Mockito.RETURNS_SELF);
    Mockito.when(catalog.buildTable(Mockito.any(), Mockito.any())).thenReturn(builder);
    Mockito.when(builder.create()).thenReturn(table);

    CreateTableRequest createRequest =
        CreateTableRequest.builder()
            .withName("my_table")
            .withSchema(new Schema(Types.NestedField.required(1, "id", Types.IntegerType.get())))
            .build();

    LoadTableResponse res =
        execute(HTTPMethod.POST, TABLES_PATH, null, createRequest, response);

    Assertions.assertNotNull(res);
    String expectedETag = ETagProvider.of(METADATA_LOCATION, DEFAULT_SNAPSHOT_PARAMS);
    Mockito.verify(response).setHeader("ETag", expectedETag);
  }

  @Test
  void testStageCreateTableDoesNotSetETagHeader() throws Exception {
    CreateTableRequest stageCreateRequest =
        CreateTableRequest.builder()
            .withName("staged_table")
            .withLocation("file:///tmp/staged_table")
            .withSchema(new Schema(Types.NestedField.required(1, "id", Types.IntegerType.get())))
            .stageCreate()
            .build();

    LoadTableResponse res =
        execute(HTTPMethod.POST, TABLES_PATH, null, stageCreateRequest, response);

    Assertions.assertNotNull(res);
    Assertions.assertNull(res.metadataLocation(), "Staged table creation must have null metadata location");
    Mockito.verify(response, Mockito.never()).setHeader(Mockito.eq("ETag"), Mockito.anyString());
  }

  @Test
  void testRegisterTableSetsETagHeader() throws Exception {
    Mockito.when(catalog.registerTable(Mockito.any(), Mockito.any(), Mockito.anyBoolean()))
        .thenReturn(table);
    Mockito.when(catalog.registerTable(Mockito.any(), Mockito.any())).thenReturn(table);

    RegisterTableRequest registerRequest = Mockito.mock(RegisterTableRequest.class);
    Mockito.when(registerRequest.name()).thenReturn("my_table");
    Mockito.when(registerRequest.metadataLocation()).thenReturn(METADATA_LOCATION);

    LoadTableResponse res =
        execute(HTTPMethod.POST, REGISTER_PATH, null, registerRequest, response);

    Assertions.assertNotNull(res);
    String expectedETag = ETagProvider.of(METADATA_LOCATION, DEFAULT_SNAPSHOT_PARAMS);
    Mockito.verify(response).setHeader("ETag", expectedETag);
  }

  @Test
  void testUpdateTableSetsETagHeader() throws Exception {
    UpdateTableRequest updateRequest = new UpdateTableRequest(List.of(), List.of());

    LoadTableResponse res =
        execute(HTTPMethod.POST, TABLE_PATH, null, updateRequest, response);

    Assertions.assertNotNull(res);
    String expectedETag = ETagProvider.of(METADATA_LOCATION, DEFAULT_SNAPSHOT_PARAMS);
    Mockito.verify(response).setHeader("ETag", expectedETag);
  }

  @Test
  void testServletServiceReturns304WithCaseInsensitiveHeaderAndEmptyBody() throws Exception {
    HMSCatalogServlet servlet = new HMSCatalogServlet(adapter);
    String matchingETag = ETagProvider.of(METADATA_LOCATION, DEFAULT_SNAPSHOT_PARAMS);
    for (String headerName : List.of("If-None-Match", "if-none-match", "IF-NONE-MATCH")) {
      HttpServletRequest request =
          mockRequest("GET", TABLE_PATH, Map.of("snapshots", new String[] {"all"}),
              Map.of(headerName, matchingETag));
      StringWriter out = new StringWriter();
      HttpServletResponse servletResponse = mockResponse(out);

      servlet.service(request, servletResponse);

      Mockito.verify(servletResponse).setStatus(HttpServletResponse.SC_NOT_MODIFIED);
      Mockito.verify(servletResponse).setHeader("ETag", matchingETag);
      Assertions.assertEquals("", out.toString(), "Response body must be empty on 304");
    }
  }

  @Test
  void testServletServiceReturns200WithFullBodyWhenPreviousSnapshotETagIsSent() throws Exception {
    HMSCatalogServlet servlet = new HMSCatalogServlet(adapter);
    String previousSnapshotETag = ETagProvider.of(STALE_METADATA_LOCATION, DEFAULT_SNAPSHOT_PARAMS);
    HttpServletRequest request =
        mockRequest("GET", TABLE_PATH, Map.of("snapshots", new String[] {"all"}),
            Map.of("If-None-Match", previousSnapshotETag));
    StringWriter out = new StringWriter();
    HttpServletResponse servletResponse = mockResponse(out);

    servlet.service(request, servletResponse);

    Mockito.verify(servletResponse, Mockito.never()).setStatus(HttpServletResponse.SC_NOT_MODIFIED);
    Mockito.verify(servletResponse)
        .setHeader("ETag", ETagProvider.of(METADATA_LOCATION, DEFAULT_SNAPSHOT_PARAMS));
    Assertions.assertTrue(
        out.toString().contains("metadata-location"),
        "Response body must contain table metadata JSON on 200 OK");
  }

  @Test
  void testServletServiceReturns204WithEmptyBodyForVoidOperations() throws Exception {
    Mockito.when(catalog.tableExists(Mockito.any())).thenReturn(true);
    Mockito.when(catalog.dropTable(Mockito.any(), Mockito.anyBoolean())).thenReturn(true);
    HMSCatalogServlet servlet = new HMSCatalogServlet(adapter);

    for (String method : List.of("HEAD", "DELETE")) {
      HttpServletRequest request = mockRequest(method, TABLE_PATH, Map.of(), Map.of());
      StringWriter out = new StringWriter();
      HttpServletResponse servletResponse = mockResponse(out);

      servlet.service(request, servletResponse);

      Mockito.verify(servletResponse).setStatus(HttpServletResponse.SC_NO_CONTENT);
      Assertions.assertEquals("", out.toString(), "Response body must be empty on 204");
    }
  }

  private static HttpServletRequest mockRequest(
      String method,
      String path,
      Map<String, String[]> queryParams,
      Map<String, String> headers) {
    HttpServletRequest request = Mockito.mock(HttpServletRequest.class);
    Mockito.when(request.getMethod()).thenReturn(method);
    Mockito.when(request.getPathInfo()).thenReturn("/" + path);
    Mockito.when(request.getParameterMap()).thenReturn(queryParams);
    Mockito.when(request.getHeaderNames()).thenReturn(Collections.enumeration(headers.keySet()));
    headers.forEach((name, value) -> Mockito.when(request.getHeader(name)).thenReturn(value));
    return request;
  }

  private static HttpServletResponse mockResponse(StringWriter out) throws Exception {
    HttpServletResponse servletResponse = Mockito.mock(HttpServletResponse.class);
    Mockito.when(servletResponse.getWriter()).thenReturn(new PrintWriter(out));
    return servletResponse;
  }
}
