def strip_keep_lines(src):
    out=[];i=0;L=B=S=T=CH=False
    while i<len(src):
        c=src[i]; nx=src[i+1] if i+1<len(src) else '\0'
        if L:
            if c=='\n': L=False; out.append(c)
            else: out.append(' ')
            i+=1
        elif B:
            if c=='*' and nx=='/': B=False; out.append('  '); i+=2
            else: out.append(c if c=='\n' else ' '); i+=1
        elif T:
            if c=='"' and nx=='"' and i+2<len(src) and src[i+2]=='"': T=False; out.append('   '); i+=3
            else: out.append(c if c=='\n' else ' '); i+=1
        elif S:
            if c=='\\': out.append('  '); i+=2
            elif c=='"': S=False; out.append(' '); i+=1
            else: out.append(c if c=='\n' else ' '); i+=1
        elif CH:
            if c=='\\': out.append('  '); i+=2
            elif c=="'": CH=False; out.append(' '); i+=1
            else: out.append(' '); i+=1
        elif c=='/' and nx=='/': L=True; out.append('  '); i+=2
        elif c=='/' and nx=='*': B=True; out.append('  '); i+=2
        elif c=='"' and nx=='"' and i+2<len(src) and src[i+2]=='"': T=True; out.append('   '); i+=3
        elif c=='"': S=True; out.append(' '); i+=1
        elif c=="'": CH=True; out.append(' '); i+=1
        else: out.append(c); i+=1
    return ''.join(out)
