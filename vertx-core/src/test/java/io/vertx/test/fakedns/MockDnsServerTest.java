/*
 * Copyright (c) 2011-2026 Contributors to the Eclipse Foundation
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 */
package io.vertx.test.fakedns;

import io.netty.handler.codec.dns.DnsMessage;
import io.netty.handler.codec.dns.DnsQuestion;
import io.netty.handler.codec.dns.DnsRecordType;
import io.netty.handler.codec.dns.DnsSection;
import io.netty.util.ReferenceCountUtil;
import io.vertx.core.Vertx;
import org.junit.After;
import org.junit.Test;
import org.xbill.DNS.AAAARecord;
import org.xbill.DNS.ARecord;
import org.xbill.DNS.CNAMERecord;
import org.xbill.DNS.DClass;
import org.xbill.DNS.DNAMERecord;
import org.xbill.DNS.Flags;
import org.xbill.DNS.MXRecord;
import org.xbill.DNS.Message;
import org.xbill.DNS.NSRecord;
import org.xbill.DNS.Name;
import org.xbill.DNS.PTRRecord;
import org.xbill.DNS.Rcode;
import org.xbill.DNS.Record;
import org.xbill.DNS.SRVRecord;
import org.xbill.DNS.Section;
import org.xbill.DNS.SimpleResolver;
import org.xbill.DNS.TXTRecord;
import org.xbill.DNS.Type;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Tests the mock DNS server against the dnsjava client library, so the verification does not depend
 * on Netty.
 */
public class MockDnsServerTest {

  private MockDnsServer server;

  @After
  public void tearDown() throws Exception {
    if (server != null) {
      server.stop();
      server = null;
    }
  }

  private MockDnsServer startServer(MockDnsServer.RecordStore store) {
    server = new MockDnsServer().port(0).store(store);
    server.start();
    return server;
  }

  private Message query(String name, int type) throws IOException {
    SimpleResolver resolver = new SimpleResolver(server.localAddress());
    resolver.setTimeout(Duration.ofSeconds(2));
    Message response = resolver.send(Message.newQuery(Record.newRecord(Name.fromConstantString(name), type, DClass.IN)));
    assertTrue(response.getHeader().getFlag(Flags.QR));
    assertEquals(Rcode.NOERROR, response.getHeader().getRcode());
    return response;
  }

  @Test
  public void testARecord() throws Exception {
    startServer(question -> Collections.singleton(MockDnsServer.a("vertx.io", 100, "10.0.0.1")));
    List<Record> answers = query("vertx.io.", Type.A).getSection(Section.ANSWER);
    assertEquals(1, answers.size());
    ARecord record = (ARecord) answers.get(0);
    assertEquals("vertx.io.", record.getName().toString());
    assertEquals(100, record.getTTL());
    assertEquals(InetAddress.getByName("10.0.0.1"), record.getAddress());
  }

  @Test
  public void testAAAARecord() throws Exception {
    startServer(question -> Collections.singleton(MockDnsServer.aaaa("vertx.io", 100, "::1")));
    List<Record> answers = query("vertx.io.", Type.AAAA).getSection(Section.ANSWER);
    assertEquals(1, answers.size());
    AAAARecord record = (AAAARecord) answers.get(0);
    assertEquals(InetAddress.getByName("::1"), record.getAddress());
  }

  @Test
  public void testMxRecord() throws Exception {
    startServer(question -> Collections.singleton(MockDnsServer.mx("vertx.io", 100, "mail.vertx.io", 10)));
    List<Record> answers = query("vertx.io.", Type.MX).getSection(Section.ANSWER);
    assertEquals(1, answers.size());
    MXRecord record = (MXRecord) answers.get(0);
    assertEquals("vertx.io.", record.getName().toString());
    assertEquals(10, record.getPriority());
    assertEquals("mail.vertx.io.", record.getTarget().toString());
  }

  @Test
  public void testTxtRecord() throws Exception {
    String txt = "vertx is awesome";
    startServer(question -> Collections.singleton(MockDnsServer.txt("vertx.io", 100, txt)));
    List<Record> answers = query("vertx.io.", Type.TXT).getSection(Section.ANSWER);
    assertEquals(1, answers.size());
    TXTRecord record = (TXTRecord) answers.get(0);
    assertEquals(Collections.singletonList(txt), record.getStrings());
  }

  @Test
  public void testTxtRecordTooLong() {
    char[] chars = new char[256];
    Arrays.fill(chars, 'a');
    try {
      MockDnsServer.txt("vertx.io", 100, new String(chars));
      fail();
    } catch (IllegalArgumentException expected) {
    }
  }

  @Test
  public void testSrvRecord() throws Exception {
    startServer(question -> Collections.singleton(MockDnsServer.srv("_svc._tcp.vertx.io", 100, 10, 1, 80, "svc.vertx.io")));
    List<Record> answers = query("_svc._tcp.vertx.io.", Type.SRV).getSection(Section.ANSWER);
    assertEquals(1, answers.size());
    SRVRecord record = (SRVRecord) answers.get(0);
    assertEquals("_svc._tcp.vertx.io.", record.getName().toString());
    assertEquals(10, record.getPriority());
    assertEquals(1, record.getWeight());
    assertEquals(80, record.getPort());
    assertEquals("svc.vertx.io.", record.getTarget().toString());
  }

  @Test
  public void testPtrRecord() throws Exception {
    startServer(question -> Collections.singleton(MockDnsServer.ptr("1.0.0.10.in-addr.arpa", 100, "vertx.io")));
    List<Record> answers = query("1.0.0.10.in-addr.arpa.", Type.PTR).getSection(Section.ANSWER);
    assertEquals(1, answers.size());
    PTRRecord record = (PTRRecord) answers.get(0);
    assertEquals("1.0.0.10.in-addr.arpa.", record.getName().toString());
    assertEquals("vertx.io.", record.getTarget().toString());
  }

  @Test
  public void testCnameRecord() throws Exception {
    startServer(question -> Collections.singleton(MockDnsServer.cname("vertx.io", 100, "cname.vertx.io")));
    List<Record> answers = query("vertx.io.", Type.CNAME).getSection(Section.ANSWER);
    assertEquals(1, answers.size());
    CNAMERecord record = (CNAMERecord) answers.get(0);
    assertEquals("vertx.io.", record.getName().toString());
    assertEquals("cname.vertx.io.", record.getTarget().toString());
  }

  @Test
  public void testNsRecord() throws Exception {
    startServer(question -> Collections.singleton(MockDnsServer.ns("vertx.io", 100, "ns.vertx.io")));
    List<Record> answers = query("vertx.io.", Type.NS).getSection(Section.ANSWER);
    assertEquals(1, answers.size());
    NSRecord record = (NSRecord) answers.get(0);
    assertEquals("vertx.io.", record.getName().toString());
    assertEquals("ns.vertx.io.", record.getTarget().toString());
  }

  @Test
  public void testDnameRecord() throws Exception {
    startServer(question -> Collections.singleton(MockDnsServer.dname("vertx.io", 100, "dname.vertx.io")));
    List<Record> answers = query("vertx.io.", Type.DNAME).getSection(Section.ANSWER);
    assertEquals(1, answers.size());
    DNAMERecord record = (DNAMERecord) answers.get(0);
    assertEquals("vertx.io.", record.getName().toString());
    assertEquals("dname.vertx.io.", record.getTarget().toString());
  }

  @Test
  public void testEchoesQuestion() throws Exception {
    startServer(question -> null);
    Message response = query("vertx.io.", Type.A);
    Record question = response.getQuestion();
    assertEquals("vertx.io.", question.getName().toString());
    assertEquals(Type.A, question.getType());
    assertEquals(0, response.getSection(Section.ANSWER).size());
  }

  @Test
  public void testNoStore() throws Exception {
    startServer(null);
    assertEquals(0, query("vertx.io.", Type.A).getSection(Section.ANSWER).size());
  }

  @Test
  public void testStoreFailureReportedOnStop() throws Exception {
    RuntimeException failure = new RuntimeException("boom");
    startServer(question -> {
      throw failure;
    });
    try {
      query("vertx.io.", Type.A);
      fail();
    } catch (IOException expected) {
    }
    List<Throwable> failures = server.stop();
    server = null;
    assertEquals(Collections.singletonList(failure), failures);
  }

  @Test
  public void testRecordsQueries() throws Exception {
    startServer(question -> Collections.singleton(MockDnsServer.a("vertx.io", 100, "10.0.0.1")));
    assertNull(server.pollMessage());
    query("vertx.io.", Type.A);
    query("vertx.io.", Type.AAAA);
    DnsMessage first = server.pollMessage();
    DnsQuestion firstQuestion = first.recordAt(DnsSection.QUESTION);
    assertEquals("vertx.io.", firstQuestion.name());
    assertEquals(DnsRecordType.A, firstQuestion.type());
    ReferenceCountUtil.release(first);
    DnsMessage second = server.pollMessage();
    assertEquals(DnsRecordType.AAAA, second.<DnsQuestion>recordAt(DnsSection.QUESTION).type());
    ReferenceCountUtil.release(second);
    assertNull(server.pollMessage());
  }

  @Test
  public void testStartWhileStarted() {
    startServer(null);
    try {
      server.start();
      fail();
    } catch (IllegalStateException expected) {
    }
  }

  @Test
  public void testRestart() throws Exception {
    startServer(question -> Collections.singleton(MockDnsServer.a("vertx.io", 100, "10.0.0.1")));
    assertEquals(1, query("vertx.io.", Type.A).getSection(Section.ANSWER).size());
    server.stop();
    server.start();
    assertEquals(1, query("vertx.io.", Type.A).getSection(Section.ANSWER).size());
  }

  @Test
  public void testDefaultBinding() throws Exception {
    server = new MockDnsServer();
    server.start();
    InetSocketAddress localAddress = server.localAddress();
    assertEquals(MockDnsServer.IP_ADDRESS, localAddress.getAddress().getHostAddress());
    assertEquals(MockDnsServer.PORT, localAddress.getPort());
  }

  @Test
  public void testVertxTransport() throws Exception {
    Vertx vertx = Vertx.vertx();
    try {
      server = new MockDnsServer(vertx)
        .port(0)
        .store(question -> Collections.singleton(MockDnsServer.a("vertx.io", 100, "10.0.0.1")));
      server.start();
      List<Record> answers = query("vertx.io.", Type.A).getSection(Section.ANSWER);
      assertEquals(1, answers.size());
      assertEquals(InetAddress.getByName("10.0.0.1"), ((ARecord) answers.get(0)).getAddress());
      server.stop();
      server = null;
    } finally {
      vertx.close().await();
    }
  }
}
