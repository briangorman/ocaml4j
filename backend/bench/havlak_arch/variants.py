"""Closed-world experiments for generated M_Havlak.java at b7b097e only."""
from pathlib import Path
import re, subprocess, shutil, sys
work=Path(sys.argv[1]).resolve()
cp=subprocess.check_output(['backend/corecp.sh'],text=True).strip()+':'+str(work/'jstd-new/classes')
for variant in sys.argv[2:]:
    dest=work/variant
    dest.mkdir(exist_ok=True)
    shutil.copytree(work/'stock/classes',dest/'classes',dirs_exist_ok=True)
    s=(work/'original/M_Havlak.java').read_text()
    def change(old,new,expected=None):
        global s
        count=s.count(old)
        assert count and (expected is None or count==expected),(old,count)
        s=s.replace(old,new)
    if 'v' in variant:
        s,n=re.subn(r'new TRec1_R4_14\(0, M_Som.camlSom\$2e2, 0L, 0L, (\d+)L\)',r'new Vec(\1)',s)
        assert n==12
        change('TRec1_R4_14.', 'Vec.')
        change('Rt.arrayGet(', 'Vec.read(',11)
        for name,method in [('at_353','at'),('at_put_364','put'),('append_369','append'),('add_476','add')]:
            change('M_Som.camlSom$2e'+name+'(', 'Vec.'+method+'(')
        for expr in ['identity_452(Long.valueOf(0L), Long.valueOf(0L))',
                     'create_inner_949(Long.valueOf(10L), equal_16)',
                     'create_inner_949(Long.valueOf(10L), equal_27)']:
            change('M_Som.camlSom$2e'+expr,'new Block2(0, new Vec(10), 0L)')
    if 'd' in variant:
        change('M_Som.camlSom$2ecreate_inner_1120(Long.valueOf(16L), Long.valueOf(0L))','new Numbers()',1)
        change('M_Som.camlSom$2eat_put_585(', 'Numbers.put(',2)
        change('M_Som.camlSom$2eremove_all_593(', 'Numbers.clear(',1)
        a=s.index('{',s.index('public static long camlHavlak$2enumber_of_572$u'))
        s=s[:a+1]+'\nreturn Numbers.get(Rt.f4(f_1), bb_2);'+s[s.index('\n}',a):]
    if 'r' in variant:
        change('new TRec1_R4_8(0, Long.valueOf(0L), Long.valueOf(0L), Long.valueOf(0L), 0L)','new Node()')
        change('TRec1_R4_8.', 'Node.')
        for k in ['node_1','node_2']:
            for i in [1,2]:
                old=f'Node.so{i}({k}, Long.valueOf(0L))'
                if old in s: change(old,f'Node.so{i}({k}, null)')
        change('Node.so1(node_1, new Block1(0, bb_2))','Node.so1(node_1, bb_2)')
        change('Object t5 = new Block1(0, loop_4);','Object t5 = loop_4;')
        for k in ['$2amatch$2a_'+str(i) for i in [6,11,46,7]]+['param_8']:
            change(k+' instanceof Long', k+' == null',1)
            change('Rt.f0(((Object) '+k+'))',k,1)
        s,n=re.subn(r'return new BlockN\(0, cfg_1, lsg_2, t6, t5, r4, .*?;','return new Finder(cfg_1,lsg_2,t6,t5,r4);',s)
        assert n==1
        a=s.index('Rt.setm6(f_1,')
        b=s.index('Rt.seti5(f_1, size_7);',a)+len('Rt.seti5(f_1, size_7);')
        s=s[:a]+'''Finder state = (Finder)f_1;
state.header = new int[(int)size_7];
state.types = new byte[(int)size_7];
state.last = new int[(int)size_7];
state.nodes = new Node[(int)size_7];
state.max = size_7;'''+s[b:]
        for v in ['f_1','f_2','cv_2']:
            for method,field in zip(['f0','f1','f2','f3','f4','fi5','fm6','fm7','fN8','fN9'],
                                    ['cfg','lsg','nonback','back','numbers','max','header','types','last','nodes']):
                if v=='cv_2' and field in ('cfg','lsg'): continue
                old='Rt.'+method+'('+v+')' if not method.startswith('fN') else 'Rt.fN('+v+', '+method[-1]+')'
                s=s.replace(old,'((Finder)'+v+').'+field)
        for old,new in [('aset','set'),('aget','get'),('ageti','getInt'),('aseti','setInt'),('getOctet','getByte'),('setOctet','setByte')]:
            change('Rt.'+old+'(', 'Finder.'+new+'(')
    kernels=(work/'Kernels.java').read_text()
    if 'b' in variant:
        # Distinguish direct lookup from the benefit of primitive values.
        kernels=kernels.replace('long value;', 'Long value;').replace('int h,long v)', 'int h,Long v)')
    if 'x' in variant:
        # Same sets, but store the vector directly after resolving the equality function.
        kernels=kernels.replace('(Vec)Rt.f0(set)', '(Vec)set')
        change('new Block2(0, new Vec(10), 0L)', 'new Vec(10)',4)
        for var in ['s_7','s_13','s_15']:
            change('Rt.f0(((Object) '+var+'))', var)
        for a,b in [('t5','t4'),('t7','t6'),('e_1','cv_2')]:
            change('Rt.eq('+a+', '+b+')','('+a+' == '+b+')')
        s,n=re.subn(r'Object loop_5 = new BlockN.*?;', 'Object loop_5 = new Loop(r4,r3,bb_1,is_reducible_2);',s)
        assert n==1
        change('Rt.setm2(loop_1, new Block1(0, parent_2))','((Loop)loop_1).parent=(Loop)parent_2')
        change('Rt.fm2(liter_1)','((Loop)liter_1).parent')
        change('param_3 instanceof Long','param_3 == null',1)
        for k in ['loop_1','parent_2']:
            change('Rt.f1('+k+')','((Loop)'+k+').children')
        change('Vec.add(Rt.f0(', 'Vec.add(Loop.blocks(',1)
        change('Rt.f0(cv_4)', 'Loop.blocks(cv_4)')
        change('Rt.setN(loop_1, 8, Long.valueOf(depth_2))','((Loop)loop_1).depth=(int)depth_2')
        for i,field in enumerate(['root','nesting','count'],5):
            change('Rt.seti'+str(i)+'(', 'Loop.'+field+'(')
        change('Rt.fi5(liter_1)', '((Loop)liter_1).root')
        for name in ('liter_1','cv_3'):
            change('Rt.fi6('+name+')','((Loop)'+name+').nesting')
    (dest/'Kernels.java').write_text(kernels)
    (dest/'M_Havlak.java').write_text(s)
    subprocess.run(['javac','-proc:none','-cp',cp+':'+str(dest/'classes'),'-d',dest/'classes',dest/'Kernels.java',dest/'M_Havlak.java'],check=True)
