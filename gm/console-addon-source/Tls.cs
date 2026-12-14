using System;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using Org.BouncyCastle.Tls;
using Org.BouncyCastle.Tls.Crypto;
using Org.BouncyCastle.Tls.Crypto.Impl.BC;
using Org.BouncyCastle.Pkcs;
using Certificate=Org.BouncyCastle.Tls.Certificate;
sealed class NativeTls:DefaultTlsServer{
 readonly Pkcs12Store store;
 public NativeTls(Pkcs12Store v):base(new BcTlsCrypto()){store=v;}
 public static Pkcs12Store Open(string path,out string pin,bool testing){
 try{return Load(path,out pin);}
 catch(CryptographicException) when(File.Exists(path)){
 if(!testing&&System.Windows.MessageBox.Show("当前 Windows 用户无法解密旧 GM 证书。备份旧证书并为本机生成新证书？之后需重新复制指纹。","迁移 GM 证书",System.Windows.MessageBoxButton.YesNo,System.Windows.MessageBoxImage.Warning,System.Windows.MessageBoxResult.No)!=System.Windows.MessageBoxResult.Yes)throw new Exception("旧证书不可用，已取消迁移");
 string temp=path+"."+Guid.NewGuid().ToString("N");
 var result=Load(temp,out pin);
 File.Replace(temp,path,path+".backup-"+Guid.NewGuid().ToString("N"));
 if(testing)Console.WriteLine("PASS TLS recovery");
 return result;
 }}
 static Pkcs12Store Load(string path,out string pin){

 if(!File.Exists(path)){
 using(var rsa=new RSACng(2048)){
 var req=new System.Security.Cryptography.X509Certificates.CertificateRequest("CN=GM60",rsa,HashAlgorithmName.SHA256,RSASignaturePadding.Pkcs1);
 using(var x=req.CreateSelfSigned(DateTimeOffset.Now.AddMinutes(-5),DateTimeOffset.Now.AddYears(3))){
 var bytes=ProtectedData.Protect(x.Export(X509ContentType.Pfx),null,DataProtectionScope.CurrentUser);
 using(var f=new FileStream(path,FileMode.CreateNew))f.Write(bytes,0,bytes.Length);
 }}}
 var v=new Pkcs12StoreBuilder().Build();v.Load(new MemoryStream(ProtectedData.Unprotect(File.ReadAllBytes(path),null,DataProtectionScope.CurrentUser)),new char[0]);
 var crt=v.GetCertificate(v.Aliases.First(v.IsKeyEntry)).Certificate;crt.CheckValidity();
 pin=Wire.Pin(new X509Certificate2(crt.GetEncoded()));return v;}
 protected override Org.BouncyCastle.Tls.ProtocolVersion[] GetSupportedVersions(){return new[]{Org.BouncyCastle.Tls.ProtocolVersion.TLSv12};}
 protected override int[] GetSupportedCipherSuites(){return new[]{CipherSuite.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256,CipherSuite.TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384};}
 protected override TlsCredentialedSigner GetRsaSignerCredentials(){
 var alias=store.Aliases.First(store.IsKeyEntry);
 var chain=new Certificate(new[]{Crypto.CreateCertificate(store.GetCertificate(alias).Certificate.GetEncoded())});
 return new BcDefaultTlsCredentialedSigner(new TlsCryptoParameters(m_context),(BcTlsCrypto)Crypto,store.GetKey(alias).Key,chain,new SignatureAndHashAlgorithm(Org.BouncyCastle.Tls.HashAlgorithm.sha256,SignatureAlgorithm.rsa));}
 public Stream Accept(Stream wire){var protocol=new TlsServerProtocol(wire);protocol.Accept(this);return protocol.Stream;}
}


