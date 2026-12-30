// TetherGuard 15.1, C++17. Windows CNG + DPAPI; explicit device ID; authenticated presence only.
// --monitor is the existing console mode; --companion uses a private stdin pipe. Non-Windows builds use loopback fixtures only.
#ifdef _WIN32
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#ifndef _WIN32_WINNT
#define _WIN32_WINNT 0x0601
#endif
#include <conio.h>
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <wincrypt.h>
#if __has_include(<dpapi.h>)
#include <dpapi.h>
#endif
#include <bcrypt.h>
#else
#include <poll.h>
#include <arpa/inet.h>
#include <unistd.h>
#include <sys/socket.h>
#include <openssl/hmac.h>
#include <openssl/rand.h>
#endif
#include <array>
#include <chrono>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <regex>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>

using ByteValue = unsigned char;
using std::string;
struct KeyView { ByteValue* data; unsigned length; };
void check(bool pass, const char* reason) {
    if (!pass) throw std::runtime_error(reason);
}
bool validDevice(const string& id) {
    static const std::regex allowed("[a-z][a-z0-9]{2,7}");
    static const std::regex reserved("con|prn|aux|nul|com[1-9]|lpt[1-9]");
    return std::regex_match(id, allowed) && !std::regex_match(id, reserved);
}
template<size_t N> string hexText(const std::array<ByteValue,N>& b) {
    const char* alphabet = "0123456789abcdef";
    string out;
    for (ByteValue x : b) { out += alphabet[x >> 4]; out += alphabet[x & 15]; }
    return out;
}
#ifdef _WIN32
// Keep the decrypted key in the DPAPI buffer until the test ends.
struct LocalKey {
    DATA_BLOB plain{};
    LocalKey() = default;
    LocalKey(const LocalKey&) = delete;
    LocalKey& operator=(const LocalKey&) = delete;
    ~LocalKey() {
        if (plain.pbData) {
            SecureZeroMemory(plain.pbData, plain.cbData);
            LocalFree(plain.pbData);
        }
    }
    KeyView load(const string& device) {
        wchar_t root[32768]{};
        const DWORD length = GetEnvironmentVariableW(L"LOCALAPPDATA", root, 32768);
        check(length > 0 && length < 32768, "LOCALAPPDATA is unavailable.");
        const auto path = std::filesystem::path(root) / L"TetherGuard" / (device + ".key");
        std::ifstream file(path, std::ios::binary | std::ios::ate);
        check(file.is_open(), "Cannot open the selected device key. Check the original Windows account and file.");
        const std::streamoff size = file.tellg();
        check(size > 0 && size <= 65536, "Unexpected protected key file size.");
        std::vector<ByteValue> blob(static_cast<size_t>(size));
        file.seekg(0);
        check(bool(file.read(reinterpret_cast<char*>(blob.data()), size)), "Cannot read the protected file.");
        DATA_BLOB encrypted{static_cast<DWORD>(size),blob.data()};
        check(CryptUnprotectData(&encrypted,nullptr,nullptr,nullptr,nullptr,
              CRYPTPROTECT_UI_FORBIDDEN,&plain) != FALSE, "DPAPI failed. Check the original PC and Windows account.");
        check(plain.cbData == 32 && plain.pbData, "Expected a 32-byte pairing key.");
        bool same = true, demo = true;
        for (unsigned i = 0; i < 32; ++i) {
            same &= plain.pbData[i] == plain.pbData[0];
            demo &= plain.pbData[i] == i;
        }
        check(!same && !demo, "Refusing a demo or repeated-byte key.");
        return {plain.pbData,32};
    }
};
// Keep duplicate companion instances from authenticating the same identity
// simultaneously on this Windows session. The existing console tool remains
// separate; users must close old console senders before using the GUI.
struct CompanionInstance {
    HANDLE handle=nullptr;
    CompanionInstance(const string& id,bool enabled) {
        if(!enabled) return;
        const std::wstring name=L"Local\\TetherGuardCompanion_"+std::wstring(id.begin(),id.end());
        handle=CreateMutexW(nullptr,FALSE,name.c_str());
        const DWORD result=GetLastError();
        check(handle!=nullptr,"Unable to create sender instance guard.");
        if(result==ERROR_ALREADY_EXISTS) {
            CloseHandle(handle); handle=nullptr;
            throw std::runtime_error("This device already has a running companion sender. Stop it first.");
        }
    }
    ~CompanionInstance(){ if(handle) CloseHandle(handle); }
    CompanionInstance(const CompanionInstance&)=delete;
    CompanionInstance& operator=(const CompanionInstance&)=delete;
};
struct MacHandles {
    BCRYPT_ALG_HANDLE alg{};
    BCRYPT_HASH_HANDLE hash{};
    ~MacHandles() {
        if (hash) BCryptDestroyHash(hash);
        if (alg) BCryptCloseAlgorithmProvider(alg,0);
    }
};
#endif
string tag(KeyView key, const string& message) {
    std::array<ByteValue,32> digest{};
#ifdef _WIN32
    MacHandles h;
    check(BCryptOpenAlgorithmProvider(&h.alg,BCRYPT_SHA256_ALGORITHM,nullptr,
          BCRYPT_ALG_HANDLE_HMAC_FLAG) >= 0, "Cannot open HMAC-SHA256.");
    check(BCryptCreateHash(h.alg,&h.hash,nullptr,0,key.data,key.length,0) >= 0, "Cannot initialize HMAC.");
    auto input = reinterpret_cast<PUCHAR>(const_cast<char*>(message.data()));
    check(BCryptHashData(h.hash,input,static_cast<ULONG>(message.size()),0) >= 0, "HMAC input failed.");
    check(BCryptFinishHash(h.hash,digest.data(),32,0) >= 0, "HMAC output failed.");
#else
    unsigned n = 0;
    check(HMAC(EVP_sha256(),key.data,static_cast<int>(key.length),
          reinterpret_cast<const ByteValue*>(message.data()),message.size(),digest.data(),&n) && n==32,"HMAC failed.");
#endif
    return hexText(digest);
}
string randomId() {
    std::array<ByteValue,16> id{};
#ifdef _WIN32
    check(BCryptGenRandom(nullptr,id.data(),16,BCRYPT_USE_SYSTEM_PREFERRED_RNG) >= 0, "Random generator failed.");
#else
    check(RAND_bytes(id.data(),16)==1,"Random generator failed.");
#endif
    return hexText(id);
}
string authenticate(KeyView key,const string& body) {
    return body + "|" + tag(key,body);
}
bool verifies(KeyView key,const string& packet) {
    const auto pos = packet.rfind('|');
    if (pos == string::npos || packet.size() != pos + 65) return false;
    const auto expected = tag(key,packet.substr(0,pos));
    volatile unsigned diff = 0;
    for (size_t i=0;i<64;++i)
        diff |= static_cast<unsigned char>(expected[i] ^ packet[pos+1+i]);
    return diff == 0;
}
string heartbeat(KeyView key,const string& device,const string& session,int sequence) {
    return authenticate(key,"TG1|" + device + "|" + session + "|" + std::to_string(sequence));
}
string readChallenge(KeyView key,const string& device,const string& nonce,const string& packet) {
    const string prefix = "TGCHALLENGE1|" + device + "|" + nonce + "|";
    if (packet.size()!=prefix.size()+32+65 || packet.compare(0,prefix.size(),prefix)!=0 ||
        packet[prefix.size()+32]!='|') return {};
    const auto session = packet.substr(prefix.size(),32);
    if (session.find_first_not_of("0123456789abcdef") != string::npos || !verifies(key,packet)) return {};
    return session;
}
void vectorTest() {
    std::array<ByteValue,20> sample{};
    sample.fill(0x0b);
    const auto packet = heartbeat({sample.data(),20},"laptop01","00112233445566778899aabbccddeeff",1);
    check(packet=="TG1|laptop01|00112233445566778899aabbccddeeff|1|"
        "bcab701e28811a20ed162333082e4f9cce21e97c38219a29e82e816ed67dee5b", "Public test vector failed.");
    std::cout << "[PASS] PowerShell HMAC test vector\n";
}
void localTest(KeyView key,const string& device) {
    const string session = randomId(), nonce = randomId();
    auto challenge = authenticate(key,"TGCHALLENGE1|"+device+"|"+nonce+"|"+session);
    check(readChallenge(key,device,nonce,challenge)==session, "Challenge check failed.");
    string wrong = nonce;
    wrong[0] = nonce[0]=='0'?'1':'0';
    check(readChallenge(key,device,wrong,challenge).empty(),"Mismatched challenge nonce accepted.");
    challenge.back() = challenge.back()=='0'?'1':'0';
    check(readChallenge(key,device,nonce,challenge).empty(),"Bad challenge tag accepted.");
    std::cout << "[PASS] Local challenge checks\n";
    for (int i=1;i<=5;++i) {
        auto p = heartbeat(key,device,session,i);
        check(p.size()==104+device.size() && verifies(key,p),"Local heartbeat failed.");
        p[p.rfind('|')-1]='9'; // change the sequence without recomputing the tag
        check(!verifies(key,p),"Modified packet accepted.");
    }
    std::cout << "[PASS] 5/5 local heartbeats verified\n"
                 "[PASS] 5/5 modified heartbeats rejected\n";
}

#ifdef _WIN32
struct Network {
    Network() {
        WSADATA data{};
        check(WSAStartup(MAKEWORD(2,2),&data)==0,"Winsock startup failed.");
    }
    ~Network(){ WSACleanup(); }
};
struct Udp {
    SOCKET s = socket(AF_INET,SOCK_DGRAM,IPPROTO_UDP);
    ~Udp(){ if (s!=INVALID_SOCKET) closesocket(s); }
    void prepare(){
        check(s!=INVALID_SOCKET,"UDP socket creation failed.");
        DWORD ms=2500;
        check(setsockopt(s,SOL_SOCKET,SO_RCVTIMEO,reinterpret_cast<const char*>(&ms),sizeof(ms))==0,
              "Could not set UDP timeout.");
    }
};
#else
struct Udp {
    int s = socket(AF_INET,SOCK_DGRAM,IPPROTO_UDP);
    ~Udp(){ if (s>=0) close(s); }
    void prepare(){
        timeval t{2,500000};
        check(s>=0 && setsockopt(s,SOL_SOCKET,SO_RCVTIMEO,&t,sizeof(t))==0,"UDP setup failed.");
    }
};
#endif
sockaddr_in address(const char* ip,unsigned short port) {
    sockaddr_in a{};
    a.sin_family=AF_INET;
    a.sin_port=htons(port);
    check(inet_pton(AF_INET,ip,&a.sin_addr)==1,"Expected an IPv4 address.");
    const auto v=ntohl(a.sin_addr.s_addr);
#ifdef _WIN32
    check((v>>24)==10 || (v>>20)==0xac1 || (v>>16)==0xc0a8,"Expected private hotspot addresses.");
#else
    check(v==0x7f000001,"Test builds are restricted to loopback.");
#endif
    return a;
}

// The desktop companion owns its child's stdin pipe. No other process or
// Windows keyboard hook is used. A closed parent pipe causes a clean stop.
int command(bool companion){
#ifdef _WIN32
    if (companion) {
        const HANDLE input=GetStdHandle(STD_INPUT_HANDLE);
        DWORD available=0;
        if (input==INVALID_HANDLE_VALUE || input==nullptr ||
            !PeekNamedPipe(input,nullptr,0,nullptr,&available,nullptr)) return 'Q';
        if (available==0) return -1;
        unsigned char byte=0;
        DWORD received=0;
        if (!ReadFile(input,&byte,1,&received,nullptr) || received!=1) return 'Q';
        return byte;
    }
    if (!_kbhit()) return -1;
    int ch=_getch();
    if(ch==0 || ch==224){ (void)_getch(); return -1; }
    return ch;
#else
    pollfd fd{STDIN_FILENO,POLLIN,0};
    if(poll(&fd,1,0)<=0) return -1;
    if (!(fd.revents & POLLIN)) return companion && (fd.revents & (POLLHUP|POLLERR|POLLNVAL)) ? 'Q' : -1;
    unsigned char b=0;
    return read(STDIN_FILENO,&b,1)==1 ? b : (companion ? 'Q' : -1);
#endif
}
void event(bool companion,const string& message) {
    if (companion) std::cout<<"TGSTATUS|"<<message<<std::endl;
}
enum class Action { Next, Renew, Quit };
Action waitForControl(int milliseconds,bool companion){
    bool paused=false;
    auto until=std::chrono::steady_clock::now()+std::chrono::milliseconds(milliseconds);
    do {
        int c=command(companion);
        if(c=='q'||c=='Q') return Action::Quit;
        if(!paused && (c=='p'||c=='P')){
            paused=true;
            std::cout<<"Paused. R resumes, Q quits."<<std::endl;
            event(companion,"paused");
        }
        if(paused && (c=='r'||c=='R')){
            std::cout<<"Resuming with a fresh challenge."<<std::endl;
            event(companion,"resuming");
            return Action::Renew;
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(50));
    } while(paused || std::chrono::steady_clock::now()<until);
    return Action::Next;
}
void liveTest(KeyView key,const string& device,const char* phone,const char* laptop,bool companion) {
#ifdef _WIN32
    Network network;
#endif
    const auto peer=address(phone,45679), local=address(laptop,0);
    if (companion) event(true,"waiting");
    else std::cout<<"P pauses, R resumes, Q quits. Keep this window focused for controls."<<std::endl;
    unsigned long long sent=0;
    int failures=0;
    for(;;){
        if (companion && waitForControl(0,true)==Action::Quit) return;
        Udp udp;
        udp.prepare();
        check(bind(udp.s,reinterpret_cast<const sockaddr*>(&local),sizeof(local))==0,"Check the Wi-Fi IPv4 address.");
        check(connect(udp.s,reinterpret_cast<const sockaddr*>(&peer),sizeof(peer))==0,"Cannot select phone gateway.");
        auto transmit = [&](const string& p){
            const int length=static_cast<int>(p.size());
            check(send(udp.s,p.data(),length,0)==length,"UDP send failed.");
        };
        const string nonce=randomId();
        transmit(authenticate(key,"TGHELLO1|"+device+"|"+nonce));
        char buffer[256]{};
        const auto n=recv(udp.s,buffer,sizeof(buffer),0);
        if (companion) {
            const auto afterReceive=waitForControl(0,true);
            if(afterReceive==Action::Quit) return;
            if(afterReceive==Action::Renew) { failures=0; continue; }
        }
        if(n<=0){
            if(++failures>=3) throw std::runtime_error("No phone reply. Check Wi-Fi and Start monitoring, then relaunch.");
            std::cout<<"Waiting for phone. Retrying..."<<std::endl;
            event(companion,"waiting");
            if(waitForControl(2000,companion)==Action::Quit) return;
            continue;
        }
        auto session=readChallenge(key,device,nonce,string(buffer,static_cast<size_t>(n)));
        check(!session.empty(),"Could not verify the phone challenge. Stopped.");
        failures=0;
        std::cout<<"Phone challenge verified."<<std::endl;
        event(companion,"challenge");
        for(int i=1;i<=5;++i){
            if (companion) {
                const auto beforeSend=waitForControl(0,true);
                if(beforeSend==Action::Quit) return;
                if(beforeSend==Action::Renew) break;
            }
            transmit(heartbeat(key,device,session,i));
            std::cout<<"Sent "<<++sent<<"  |  P pause  R resume  Q quit"<<std::endl;
            event(companion,"sent|"+std::to_string(sent));
            const auto action=waitForControl(2000,companion);
            if(action==Action::Quit) return;
            if(action==Action::Renew) break;
        }
    }
}
int main(int argc,char** argv) {
    try {
        const bool companion=argc==5 && string(argv[1])=="--companion";
        const bool live=argc==5 && (string(argv[1])=="--monitor" || companion);
        const bool offline=argc==3 && string(argv[1])=="--check";
        check(live || offline,"Use --check DEVICE_ID, --monitor DEVICE_ID PHONE_IP WIFI_IP or --companion DEVICE_ID PHONE_IP WIFI_IP.");
        const string device=argv[2];
        check(validDevice(device),"Invalid or reserved device ID.");
        vectorTest();
#ifdef _WIN32
        CompanionInstance instance(device,companion);
        LocalKey storage;
        const auto key=storage.load(device);
        std::cout << "[PASS] " << device << " key opened with DPAPI (32 bytes)\n";
#else
        // These synthetic test keys are never used by the Windows build.
        check(device=="laptop01" || device=="laptop02","Loopback test IDs only.");
        std::array<ByteValue,32> fixture{};
        fixture.fill(device=="laptop01" ? 0x41 : 0x42);
        const KeyView key{fixture.data(),32};
        std::cout << "Loopback fixture only. Windows key access untested.\n";
#endif
        localTest(key,device);
        std::cout << "Device: " << device << " | read-only lab UDP 45679\n";
        if(live) {
            liveTest(key,device,argv[3],argv[4],companion);
            event(companion,"stopped");
        }
        else std::cout << "LOCAL CHECK PASSED - no packets sent.\n";
        return 0;
    } catch(const std::exception& e) {
        std::cerr << "[FAIL] " << e.what() << std::endl;
        return 1;
    }
}
